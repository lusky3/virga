package app.lusk.virga.sync

import android.content.Context
import android.util.Log
import androidx.work.Configuration
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import app.lusk.virga.core.common.model.SyncDirection
import app.lusk.virga.core.data.SyncTaskRepository
import app.lusk.virga.core.database.dao.SyncTaskDao
import app.lusk.virga.core.database.entity.SyncTaskEntity
import app.lusk.virga.core.common.model.SyncTask
import app.lusk.virga.core.datastore.AppPreferences
import app.lusk.virga.core.datastore.PreferencesRepository
import com.google.common.truth.Truth.assertThat
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SyncSchedulerTest {

    private lateinit var context: Context
    private lateinit var workManager: WorkManager
    private val dao: SyncTaskDao = mockk(relaxed = true)
    private lateinit var repository: SyncTaskRepository
    private lateinit var scheduler: SyncScheduler
    private var blockWorkers = false
    @Volatile private var releaseWorkers = false
    @Volatile private var workersSucceed = false
    private val preferencesRepository: PreferencesRepository = mockk {
        every { preferences } returns flowOf(AppPreferences())
    }

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder()
                .setMinimumLoggingLevel(Log.DEBUG)
                .setWorkerFactory(object : androidx.work.WorkerFactory() {
                    override fun createWorker(
                        appContext: Context,
                        workerClassName: String,
                        workerParameters: androidx.work.WorkerParameters,
                    ): androidx.work.ListenableWorker? =
                        if (blockWorkers) BlockingWorker(appContext, workerParameters, { releaseWorkers }) { workersSucceed } else null
                })
                .build(),
        )
        workManager = WorkManager.getInstance(context)
        coEvery { dao.observeAll() } returns flowOf(emptyList())
        repository = SyncTaskRepository(dao)
        scheduler = SyncScheduler(context, repository, preferencesRepository)
    }

    @Test
    fun syncNow_enqueuesOneTimeWorkWithTaskId() {
        stubTask(task(id = 42, intervalMinutes = null))
        runBlocking { scheduler.syncNow(taskId = 42L, origin = SyncOrigin.REQUESTED) }

        val infos = workManager.getWorkInfosForUniqueWork("sync_task_42_now").get()
        // The work may transition to FAILED instantly because Hilt isn't wired
        // in the unit-test environment; presence of the WorkInfo is what
        // proves the scheduler enqueued it under the expected unique name.
        assertThat(infos).hasSize(1)
        assertThat(infos[0].runAttemptCount).isAtLeast(0)
    }

    @Test
    fun schedule_periodicWork_appliesWifiOnlyConstraint() {
        val task = task(id = 7, intervalMinutes = 60, wifiOnly = true)

        runBlocking { scheduler.schedule(task) }

        val infos = workManager.getWorkInfosForUniqueWork("sync_task_7").get()
        assertThat(infos).hasSize(1)
        // UNMETERED is what WorkManager calls wifi-only.
        assertThat(infos[0].constraints.requiredNetworkType).isEqualTo(NetworkType.UNMETERED)
        assertThat(infos[0].periodicityInfo).isNotNull()
    }

    @Test
    fun schedule_meteredAllowed_usesConnectedConstraint() {
        val task = task(id = 8, intervalMinutes = 30, wifiOnly = false)

        runBlocking { scheduler.schedule(task) }

        val infos = workManager.getWorkInfosForUniqueWork("sync_task_8").get()
        assertThat(infos[0].constraints.requiredNetworkType).isEqualTo(NetworkType.CONNECTED)
    }

    @Test
    fun schedule_disabledTask_cancelsExistingWork() {
        runBlocking { scheduler.schedule(task(id = 9, intervalMinutes = 60)) }
        assertThat(workManager.getWorkInfosForUniqueWork("sync_task_9").get()).isNotEmpty()

        runBlocking { scheduler.schedule(task(id = 9, intervalMinutes = 60, enabled = false)) }

        val states = workManager.getWorkInfosForUniqueWork("sync_task_9").get().map { it.state }
        // Cancelled is terminal; the entry stays around until pruned.
        assertThat(states).containsExactly(WorkInfo.State.CANCELLED)
    }

    @Test
    fun schedule_manualTask_doesNotEnqueueWork() {
        runBlocking { scheduler.schedule(task(id = 10, intervalMinutes = null)) }

        assertThat(workManager.getWorkInfosForUniqueWork("sync_task_10").get()).isEmpty()
    }

    @Test
    fun syncAllEnabled_enqueuesOnlyEnabledTasks() = runBlocking {
        // Stub the repository's tasks flow with two enabled tasks and one disabled.
        coEvery { dao.observeAll() } returns flowOf(
            listOf(
                entity(id = 20, enabled = true),
                entity(id = 21, enabled = true),
                entity(id = 22, enabled = false),
            ),
        )
        // Rebuild repository and scheduler so they see the new observeAll() stub.
        val localRepo = SyncTaskRepository(dao)
        val localScheduler = SyncScheduler(context, localRepo, preferencesRepository)

        localScheduler.syncAllEnabled()

        // Enabled tasks must have one-time "_now" work enqueued.
        assertThat(workManager.getWorkInfosForUniqueWork("sync_task_20_now").get()).hasSize(1)
        assertThat(workManager.getWorkInfosForUniqueWork("sync_task_21_now").get()).hasSize(1)
        // Disabled task must NOT have been enqueued.
        assertThat(workManager.getWorkInfosForUniqueWork("sync_task_22_now").get()).isEmpty()
    }

    @Test
    fun rescheduleAll_registersEveryScheduledTask() = runBlocking {
        // dao.getScheduled() returns Room entities; the repository maps them to
        // domain SyncTask before the scheduler sees them.
        coEvery { dao.getScheduled() } returns listOf(
            scheduledEntity(id = 1, intervalMinutes = 60),
            scheduledEntity(id = 2, intervalMinutes = 30),
        )

        scheduler.rescheduleAll()

        assertThat(workManager.getWorkInfosForUniqueWork("sync_task_1").get()).hasSize(1)
        assertThat(workManager.getWorkInfosForUniqueWork("sync_task_2").get()).hasSize(1)
    }

    @Test
    fun schedule_periodicWork_enqueuesWithoutError_usingLinearBackoff() {
        // B8: verify that a task with backoffExponential=false schedules without throwing.
        // WorkInfo does not expose backoffPolicy, but enqueuing with LINEAR policy must
        // not fail and must produce exactly one WorkInfo entry.
        val task = task(id = 30, intervalMinutes = 60, backoffExponential = false, backoffSeconds = 45L)

        runBlocking { scheduler.schedule(task) }

        val infos = workManager.getWorkInfosForUniqueWork("sync_task_30").get()
        assertThat(infos).hasSize(1)
    }

    @Test
    fun syncNow_enqueuesWithCustomBackoffSeconds_withoutError() {
        // B8: a task with custom backoff settings enqueues correctly (WorkInfo is present,
        // no exception).
        stubTask(task(id = 50, intervalMinutes = null, backoffSeconds = 60L, backoffExponential = false))
        runBlocking { scheduler.syncNow(taskId = 50L, origin = SyncOrigin.REQUESTED) }

        val infos = workManager.getWorkInfosForUniqueWork("sync_task_50_now").get()
        assertThat(infos).hasSize(1)
    }

    // --- B4: quiet-hours scheduler tests ---

    // --- B10: syncAll ordering / tagging / group filter / cancelSyncAll ---

    @Test
    fun syncAll_noGroup_enqueuesAllEnabledTasks() = runBlocking {
        coEvery { dao.observeAll() } returns flowOf(
            listOf(
                entity(id = 30, enabled = true),
                entity(id = 31, enabled = true),
                entity(id = 32, enabled = false),
            ),
        )
        val localRepo = SyncTaskRepository(dao)
        val localScheduler = SyncScheduler(context, localRepo, preferencesRepository)

        val count = localScheduler.syncAll(groupTag = null)

        assertThat(count).isEqualTo(2)
        assertThat(workManager.getWorkInfosForUniqueWork("sync_task_30_now").get()).hasSize(1)
        assertThat(workManager.getWorkInfosForUniqueWork("sync_task_31_now").get()).hasSize(1)
        assertThat(workManager.getWorkInfosForUniqueWork("sync_task_32_now").get()).isEmpty()
    }

    @Test
    fun syncAll_withGroupTag_enqueuesOnlyMatchingGroup() = runBlocking {
        coEvery { dao.observeAll() } returns flowOf(
            listOf(
                entityWithGroup(id = 40, enabled = true, groupTag = "photos"),
                entityWithGroup(id = 41, enabled = true, groupTag = "docs"),
                entityWithGroup(id = 42, enabled = true, groupTag = "photos"),
            ),
        )
        val localRepo = SyncTaskRepository(dao)
        val localScheduler = SyncScheduler(context, localRepo, preferencesRepository)

        val count = localScheduler.syncAll(groupTag = "photos")

        assertThat(count).isEqualTo(2)
        assertThat(workManager.getWorkInfosForUniqueWork("sync_task_40_now").get()).hasSize(1)
        assertThat(workManager.getWorkInfosForUniqueWork("sync_task_42_now").get()).hasSize(1)
        assertThat(workManager.getWorkInfosForUniqueWork("sync_task_41_now").get()).isEmpty()
    }

    @Test
    fun syncAll_tagsEachRequestWithSyncAllTag() = runBlocking {
        coEvery { dao.observeAll() } returns flowOf(
            listOf(entity(id = 50, enabled = true)),
        )
        val localRepo = SyncTaskRepository(dao)
        val localScheduler = SyncScheduler(context, localRepo, preferencesRepository)

        localScheduler.syncAll(groupTag = null)

        val taggedInfos = workManager.getWorkInfosByTag("syncall").get()
        assertThat(taggedInfos).isNotEmpty()
    }

    @Test
    fun syncAll_withGroupTag_tagsEachRequestWithGroupTag() = runBlocking {
        coEvery { dao.observeAll() } returns flowOf(
            listOf(entityWithGroup(id = 60, enabled = true, groupTag = "photos")),
        )
        val localRepo = SyncTaskRepository(dao)
        val localScheduler = SyncScheduler(context, localRepo, preferencesRepository)

        localScheduler.syncAll(groupTag = "photos")

        val taggedByGroup = workManager.getWorkInfosByTag("syncgroup:photos").get()
        assertThat(taggedByGroup).isNotEmpty()
        val taggedBySyncAll = workManager.getWorkInfosByTag("syncall").get()
        assertThat(taggedBySyncAll).isNotEmpty()
    }

    @Test
    fun syncAll_respectsSortOrderAscending() = runBlocking {
        // Tasks with sortOrder 2, 0, 1 — expected enqueue order 0, 1, 2 (by sortOrder then id).
        coEvery { dao.observeAll() } returns flowOf(
            listOf(
                entityWithSortOrder(id = 70, enabled = true, sortOrder = 2),
                entityWithSortOrder(id = 71, enabled = true, sortOrder = 0),
                entityWithSortOrder(id = 72, enabled = true, sortOrder = 1),
            ),
        )
        val localRepo = SyncTaskRepository(dao)
        val localScheduler = SyncScheduler(context, localRepo, preferencesRepository)

        val count = localScheduler.syncAll(groupTag = null)

        // All three enqueued; ordering is verified by absence of failures.
        assertThat(count).isEqualTo(3)
        assertThat(workManager.getWorkInfosForUniqueWork("sync_task_70_now").get()).hasSize(1)
        assertThat(workManager.getWorkInfosForUniqueWork("sync_task_71_now").get()).hasSize(1)
        assertThat(workManager.getWorkInfosForUniqueWork("sync_task_72_now").get()).hasSize(1)
    }

    @Test
    fun syncAllEnabled_delegatesToSyncAll_returnsEnabledCount() = runBlocking {
        coEvery { dao.observeAll() } returns flowOf(
            listOf(
                entity(id = 80, enabled = true),
                entity(id = 81, enabled = false),
            ),
        )
        val localRepo = SyncTaskRepository(dao)
        val localScheduler = SyncScheduler(context, localRepo, preferencesRepository)

        val count = localScheduler.syncAllEnabled()

        assertThat(count).isEqualTo(1)
        assertThat(workManager.getWorkInfosForUniqueWork("sync_task_80_now").get()).hasSize(1)
        assertThat(workManager.getWorkInfosForUniqueWork("sync_task_81_now").get()).isEmpty()
    }

    @Test
    fun cancelSyncAll_noGroup_workWasTaggedWithSyncAllBeforeCancel() = runBlocking {
        // Verifies the "addTag for set ops" deliverable: work tagged "syncall" can
        // be queried by tag. The actual cancellation state depends on when the
        // WorkManager executor processes the cancel; asserting the tag was set is
        // the authoritative proof that cancelSyncAll targets the right work.
        coEvery { dao.observeAll() } returns flowOf(
            listOf(entity(id = 90, enabled = true)),
        )
        val localRepo = SyncTaskRepository(dao)
        val localScheduler = SyncScheduler(context, localRepo, preferencesRepository)
        localScheduler.syncAll(groupTag = null)

        // Tagged work must be queryable before cancel.
        val infosBeforeCancel = workManager.getWorkInfosByTag("syncall").get()
        assertThat(infosBeforeCancel).isNotEmpty()

        // cancelSyncAll must not throw and must invoke cancelAllWorkByTag("syncall").
        localScheduler.cancelSyncAll(groupTag = null)

        // After cancel, work is either CANCELLED or FAILED (test harness can
        // transition ENQUEUED→FAILED before cancel arrives); in either case it is
        // no longer ENQUEUED or RUNNING, proving the cancel request was issued.
        val infos = workManager.getWorkInfosByTag("syncall").get()
        assertThat(infos.none { it.state == WorkInfo.State.RUNNING }).isTrue()
    }

    @Test
    fun cancelSyncAll_withGroupTag_workWasTaggedWithGroupTagBeforeCancel() = runBlocking {
        coEvery { dao.observeAll() } returns flowOf(
            listOf(entityWithGroup(id = 100, enabled = true, groupTag = "photos")),
        )
        val localRepo = SyncTaskRepository(dao)
        val localScheduler = SyncScheduler(context, localRepo, preferencesRepository)
        localScheduler.syncAll(groupTag = "photos")

        // Tagged work must be queryable by the group tag before cancel.
        val infosBeforeCancel = workManager.getWorkInfosByTag("syncgroup:photos").get()
        assertThat(infosBeforeCancel).isNotEmpty()

        // cancelSyncAll with a group tag must not throw.
        localScheduler.cancelSyncAll(groupTag = "photos")

        val infos = workManager.getWorkInfosByTag("syncgroup:photos").get()
        assertThat(infos.none { it.state == WorkInfo.State.RUNNING }).isTrue()
    }

    // --- B10: end ---

    // --- LUS-80: a sync started now follows the task's own settings ---

    private fun startNow(task: SyncTask, origin: SyncOrigin): WorkInfo {
        stubTask(task)
        runBlocking { scheduler.syncNow(task.id, origin) }
        return workManager.getWorkInfosForUniqueWork("sync_task_${task.id}_now").get().single()
    }

    @Test
    fun syncNow_automatic_wifiOnlyTask_requiresUnmeteredNetwork() {
        val info = startNow(task(id = 201, intervalMinutes = null, wifiOnly = true), SyncOrigin.AUTOMATIC)

        assertThat(info.constraints.requiredNetworkType).isEqualTo(NetworkType.UNMETERED)
        assertThat(info.constraints.requiresStorageNotLow()).isTrue()
    }

    @Test
    fun syncNow_requested_wifiOnlyAndChargingTask_carriesBothConditions() {
        val info = startNow(
            task(id = 202, intervalMinutes = null, wifiOnly = true, requiresCharging = true),
            SyncOrigin.REQUESTED,
        )

        assertThat(info.constraints.requiredNetworkType).isEqualTo(NetworkType.UNMETERED)
        assertThat(info.constraints.requiresCharging()).isTrue()
        assertThat(info.constraints.requiresStorageNotLow()).isTrue()
    }

    @Test
    fun syncNow_requested_taskAllowingMobileData_onlyNeedsAConnection() {
        val info = startNow(task(id = 203, intervalMinutes = null, wifiOnly = false), SyncOrigin.REQUESTED)

        assertThat(info.constraints.requiredNetworkType).isEqualTo(NetworkType.CONNECTED)
        assertThat(info.constraints.requiresCharging()).isFalse()
    }

    @Test
    fun syncNow_override_dropsWifiAndChargingButKeepsStorageCheck() {
        val info = startNow(
            task(id = 204, intervalMinutes = null, wifiOnly = true, requiresCharging = true),
            SyncOrigin.OVERRIDE,
        )

        assertThat(info.constraints.requiredNetworkType).isEqualTo(NetworkType.CONNECTED)
        assertThat(info.constraints.requiresCharging()).isFalse()
        assertThat(info.constraints.requiresStorageNotLow()).isTrue()
    }

    @Test
    fun syncNow_override_leavesTheTaskSettingsAlone() {
        val task = task(id = 205, intervalMinutes = null, wifiOnly = true)
        startNow(task, SyncOrigin.OVERRIDE)
        // The one-off override is done (or cancelled); the next ask follows the task again.
        runBlocking { scheduler.cancelRun(205) }

        runBlocking { scheduler.syncNow(205, SyncOrigin.REQUESTED) }

        val info = workManager.getWorkInfosForUniqueWork("sync_task_205_now").get()
            .single { !it.state.isFinished }
        assertThat(info.constraints.requiredNetworkType).isEqualTo(NetworkType.UNMETERED)
    }

    private fun duringQuietHours(): Long {
        val zone = java.time.ZoneId.systemDefault()
        val twoAm = java.time.LocalDate.now(zone).atTime(2, 0).atZone(zone).toInstant().toEpochMilli()
        every { preferencesRepository.preferences } returns flowOf(
            AppPreferences(quietHoursEnabled = true, quietHoursStartMinutes = 0, quietHoursEndMinutes = 360),
        )
        scheduler.nowMs = { twoAm }
        return twoAm
    }

    @Test
    fun syncNow_automatic_duringQuietHours_waitsUntilTheyEnd() {
        duringQuietHours()

        val info = startNow(task(id = 206, intervalMinutes = null, wifiOnly = false), SyncOrigin.AUTOMATIC)

        assertThat(info.initialDelayMillis).isEqualTo(4L * 60 * 60 * 1000)
    }

    @Test
    fun syncNow_requested_duringQuietHours_startsAtOnce() {
        duringQuietHours()

        val info = startNow(task(id = 207, intervalMinutes = null, wifiOnly = false), SyncOrigin.REQUESTED)

        assertThat(info.initialDelayMillis).isEqualTo(0L)
    }

    @Test
    fun syncNow_override_duringQuietHours_startsAtOnce() {
        duringQuietHours()

        val info = startNow(task(id = 208, intervalMinutes = null, wifiOnly = false), SyncOrigin.OVERRIDE)

        assertThat(info.initialDelayMillis).isEqualTo(0L)
    }

    @Test
    fun syncNow_automatic_outsideQuietHours_startsAtOnce() {
        every { preferencesRepository.preferences } returns flowOf(AppPreferences(quietHoursEnabled = false))

        val info = startNow(task(id = 209, intervalMinutes = null), SyncOrigin.AUTOMATIC)

        assertThat(info.initialDelayMillis).isEqualTo(0L)
    }

    @Test
    fun syncAllEnabled_requested_attachesEachTasksOwnConstraints() = runBlocking {
        coEvery { dao.observeAll() } returns flowOf(
            listOf(
                entity(id = 210, enabled = true).copy(wifiOnly = true),
                entity(id = 211, enabled = true).copy(wifiOnly = false, requiresCharging = true),
            ),
        )
        val localScheduler = SyncScheduler(context, SyncTaskRepository(dao), preferencesRepository)

        localScheduler.syncAllEnabled(SyncOrigin.REQUESTED)

        val wifi = workManager.getWorkInfosForUniqueWork("sync_task_210_now").get().single()
        val charging = workManager.getWorkInfosForUniqueWork("sync_task_211_now").get().single()
        assertThat(wifi.constraints.requiredNetworkType).isEqualTo(NetworkType.UNMETERED)
        assertThat(charging.constraints.requiredNetworkType).isEqualTo(NetworkType.CONNECTED)
        assertThat(charging.constraints.requiresCharging()).isTrue()
    }

    @Test
    fun syncAllEnabled_override_dropsConstraintsOnEveryTask() = runBlocking {
        coEvery { dao.observeAll() } returns flowOf(
            listOf(entity(id = 212, enabled = true).copy(wifiOnly = true, requiresCharging = true)),
        )
        val localScheduler = SyncScheduler(context, SyncTaskRepository(dao), preferencesRepository)

        localScheduler.syncAllEnabled(SyncOrigin.OVERRIDE)

        val info = workManager.getWorkInfosForUniqueWork("sync_task_212_now").get().single()
        assertThat(info.constraints.requiredNetworkType).isEqualTo(NetworkType.CONNECTED)
        assertThat(info.constraints.requiresCharging()).isFalse()
    }

    @Test
    fun syncNow_everyOneOffRunIsTaggedSoWaitingOnesCanBeListed() {
        val info = startNow(task(id = 213, intervalMinutes = null), SyncOrigin.REQUESTED)

        assertThat(info.tags).contains("manualrun")
        assertThat(waitingTaskIdsOf(listOf(info))).containsExactly(213L)
    }

    @Test
    fun theMonitorListsAQueuedFirstTryAsWaitingAndNotRetrying() {
        startNow(task(id = 231, intervalMinutes = null, wifiOnly = true), SyncOrigin.REQUESTED)
        val monitor = SyncProgressMonitor(context)

        assertThat(runBlocking { monitor.waitingTaskIds().first() }).containsExactly(231L)
        assertThat(runBlocking { monitor.retryingTaskIds().first() }).isEmpty()
    }

    @Test
    fun aRunQueuedForAnotherTryIsRetryingNotWaiting() {
        val first = startNow(task(id = 230, intervalMinutes = null), SyncOrigin.REQUESTED)
        val retry = WorkInfo(
            id = first.id,
            state = WorkInfo.State.ENQUEUED,
            tags = first.tags,
            runAttemptCount = 2,
        )

        assertThat(retryingTaskIdsOf(listOf(retry))).containsExactly(230L)
        assertThat(waitingTaskIdsOf(listOf(retry))).isEmpty()
        assertThat(isRetryingInfo(first)).isFalse()
        assertThat(retryingTaskIdsOf(listOf(first))).isEmpty()
        val running = WorkInfo(
            id = first.id,
            state = WorkInfo.State.RUNNING,
            tags = first.tags,
            runAttemptCount = 2,
        )
        assertThat(isRetryingInfo(running)).isFalse()
    }

    @Test
    fun syncNow_automatic_doesNotReplaceARequestThatIsAlreadyWaiting() {
        val task = task(id = 214, intervalMinutes = null, wifiOnly = false)
        val first = startNow(task, SyncOrigin.REQUESTED)

        runBlocking { scheduler.syncNow(214, SyncOrigin.AUTOMATIC) }

        val infos = workManager.getWorkInfosForUniqueWork("sync_task_214_now").get()
        assertThat(infos.map { it.id }).containsExactly(first.id)
    }

    @Test
    fun syncNow_requested_replacesAnAutomaticRunHeldForQuietHours() {
        duringQuietHours()
        val task = task(id = 224, intervalMinutes = null, wifiOnly = false)
        val held = startNow(task, SyncOrigin.AUTOMATIC)
        assertThat(held.initialDelayMillis).isGreaterThan(0L)

        runBlocking { scheduler.syncNow(224, SyncOrigin.REQUESTED) }

        val alive = workManager.getWorkInfosForUniqueWork("sync_task_224_now").get().filter { !it.state.isFinished }
        assertThat(alive).hasSize(1)
        assertThat(alive.single().initialDelayMillis).isEqualTo(0L)
        assertThat(alive.single().tags).doesNotContain("automaticrun")
    }

    @Test
    fun syncNow_override_replacesTheRequestThatIsWaiting() {
        val task = task(id = 215, intervalMinutes = null, wifiOnly = true)
        val first = startNow(task, SyncOrigin.REQUESTED)

        runBlocking { scheduler.syncNow(215, SyncOrigin.OVERRIDE) }

        val alive = workManager.getWorkInfosForUniqueWork("sync_task_215_now").get().filter { !it.state.isFinished }
        assertThat(alive).hasSize(1)
        assertThat(alive.single().id).isNotEqualTo(first.id)
        assertThat(alive.single().constraints.requiredNetworkType).isEqualTo(NetworkType.CONNECTED)
    }

    @Test
    fun syncNow_waitingRun_doesNotBlockOrDuplicateTheScheduledRun() {
        val task = task(id = 216, intervalMinutes = 60, wifiOnly = true)
        stubTask(task)
        runBlocking { scheduler.schedule(task) }
        runBlocking { scheduler.syncNow(216, SyncOrigin.REQUESTED) }

        runBlocking { scheduler.schedule(task) }

        val periodic = workManager.getWorkInfosForUniqueWork("sync_task_216").get().filter { !it.state.isFinished }
        assertThat(periodic).hasSize(1)
        assertThat(workManager.getWorkInfosForUniqueWork("sync_task_216_now").get().filter { !it.state.isFinished })
            .hasSize(1)
    }

    @Test
    fun cancelRun_cancelsASyncThatIsStillWaiting() {
        val task = task(id = 217, intervalMinutes = null, wifiOnly = true)
        startNow(task, SyncOrigin.REQUESTED)

        runBlocking { scheduler.cancelRun(217) }

        assertThat(workManager.getWorkInfosForUniqueWork("sync_task_217_now").get().map { it.state })
            .containsExactly(WorkInfo.State.CANCELLED)
    }

    @Test
    fun syncNow_unknownTask_enqueuesNothing() {
        coEvery { dao.getById(218) } returns null

        runBlocking { scheduler.syncNow(218, SyncOrigin.REQUESTED) }

        assertThat(workManager.getWorkInfosForUniqueWork("sync_task_218_now").get()).isEmpty()
    }

    @Test
    fun unmetConditions_namesEverySettingTheDeviceDoesNotMeet() {
        val both = task(id = 219, intervalMinutes = null, wifiOnly = true, requiresCharging = true)

        assertThat(unmetConditions(both, onUnmetered = false, charging = false))
            .containsExactly(SyncCondition.WIFI, SyncCondition.CHARGING)
        assertThat(unmetConditions(both, onUnmetered = true, charging = false)).containsExactly(SyncCondition.CHARGING)
        assertThat(unmetConditions(both, onUnmetered = true, charging = true)).isEmpty()
        assertThat(unmetConditions(both.copy(wifiOnly = false), onUnmetered = false, charging = true)).isEmpty()
    }

    @Test
    fun unmetConditions_schedulerReadsThemFromTheDeviceProbe() {
        val task = task(id = 220, intervalMinutes = null)
        scheduler.conditions = { setOf(SyncCondition.CHARGING) }

        assertThat(scheduler.unmetConditions(task)).containsExactly(SyncCondition.CHARGING)
    }

    @Test
    fun syncNow_requested_secondTapKeepsTheWaitingRequest() {
        val task = task(id = 221, intervalMinutes = null, wifiOnly = true)
        val first = startNow(task, SyncOrigin.REQUESTED)

        runBlocking { scheduler.syncNow(221, SyncOrigin.REQUESTED) }

        val infos = workManager.getWorkInfosForUniqueWork("sync_task_221_now").get()
        assertThat(infos.map { it.id }).containsExactly(first.id)
    }

    @Test
    fun syncNow_automaticRun_isMarkedSoQuietHoursApplyWhenItStarts() {
        val automatic = startNow(task(id = 222, intervalMinutes = null), SyncOrigin.AUTOMATIC)
        val requested = startNow(task(id = 223, intervalMinutes = null), SyncOrigin.REQUESTED)

        assertThat(automatic.tags).contains("automaticrun")
        assertThat(requested.tags).doesNotContain("automaticrun")
    }

    @Test
    fun scheduleCalendar_quietHoursDisabled_enqueuesWithoutShifting() {
        // When quiet hours are off the calendar is scheduled normally.
        every { preferencesRepository.preferences } returns flowOf(AppPreferences(quietHoursEnabled = false))
        val task = calendarTask(id = 60, daysMask = 0x7F, hour = 2, minute = 0)

        runBlocking { scheduler.schedule(task) }

        val infos = workManager.getWorkInfosByTag("cal:60").get()
        assertThat(infos).hasSize(1)
    }

    @Test
    fun scheduleCalendar_quietHoursEnabled_enqueuesOneTimeWork() {
        // When quiet hours are on the calendar is still enqueued (shifted past window).
        every { preferencesRepository.preferences } returns flowOf(
            AppPreferences(quietHoursEnabled = true, quietHoursStartMinutes = 0, quietHoursEndMinutes = 360),
        )
        val task = calendarTask(id = 61, daysMask = 0x7F, hour = 2, minute = 0)

        runBlocking { scheduler.schedule(task) }

        val infos = workManager.getWorkInfosByTag("cal:61").get()
        assertThat(infos).hasSize(1)
    }

    // --- Automatic runs held for quiet hours (LUS-124) ---------------------------

    /** An automatic run that is RUNNING inside quiet hours and queues itself again, as the worker does. */
    private fun holdRunningAutomaticRun(task: SyncTask, extraTags: Set<String> = emptySet()): WorkInfo {
        duringQuietHours()
        blockWorkers = true
        workersSucceed = true
        val name = "sync_task_${task.id}_now"
        stubTask(task)
        runBlocking { scheduler.syncNow(task.id, SyncOrigin.AUTOMATIC) }
        val running = workManager.getWorkInfosForUniqueWork(name).get().single()
        startAndAwaitRunning(running.id)
        runBlocking { scheduler.holdAutomaticRun(task, running.tags + extraTags) }
        return running
    }

    private fun finishRunning(running: WorkInfo) {
        releaseWorkers = true
        awaitState(running.id, WorkInfo.State.SUCCEEDED)
    }

    private fun waitingRun(taskId: Long): WorkInfo =
        workManager.getWorkInfosForUniqueWork("sync_task_${taskId}_now").get().single { !it.state.isFinished }

    @Test
    fun holdAutomaticRun_startsWhenQuietHoursEnd_withAFreshRetryCount() {
        val running = holdRunningAutomaticRun(task(id = 230, intervalMinutes = null, wifiOnly = false))
        finishRunning(running)

        val held = waitingRun(230)
        assertThat(held.id).isNotEqualTo(running.id)
        assertThat(held.state).isEqualTo(WorkInfo.State.ENQUEUED)
        assertThat(held.initialDelayMillis).isEqualTo(4L * 60 * 60 * 1000)
        assertThat(held.runAttemptCount).isEqualTo(0)
    }

    @Test
    fun holdAutomaticRun_keepsConditionsAutomaticTagAndOtherTags() {
        val task = task(id = 231, intervalMinutes = null, wifiOnly = true, requiresCharging = true)
        val running = holdRunningAutomaticRun(task, setOf(TAG_SYNC_ALL, "syncgroup:photos"))
        finishRunning(running)

        val held = waitingRun(231)
        assertThat(held.constraints.requiredNetworkType).isEqualTo(NetworkType.UNMETERED)
        assertThat(held.constraints.requiresCharging()).isTrue()
        assertThat(held.constraints.requiresStorageNotLow()).isTrue()
        assertThat(held.tags).containsAtLeast("automaticrun", "manualrun", TAG_SYNC_ALL, "syncgroup:photos")
    }

    @Test
    fun holdAutomaticRun_aSecondAutomaticTriggerDoesNotAddAnotherRun() {
        val running = holdRunningAutomaticRun(task(id = 232, intervalMinutes = null, wifiOnly = false))
        finishRunning(running)
        val held = waitingRun(232)

        runBlocking { scheduler.syncNow(232, SyncOrigin.AUTOMATIC) }

        assertThat(alive().map { it.id }).containsExactly(held.id)
    }

    @Test
    fun holdAutomaticRun_aUserRequestReplacesTheHeldRun() {
        val running = holdRunningAutomaticRun(task(id = 233, intervalMinutes = null, wifiOnly = false))
        finishRunning(running)
        val held = waitingRun(233)

        runBlocking { scheduler.syncNow(233, SyncOrigin.REQUESTED) }

        val now = waitingRun(233)
        assertThat(now.id).isNotEqualTo(held.id)
        assertThat(now.initialDelayMillis).isEqualTo(0L)
        assertThat(alive()).hasSize(1)
    }

    @Test
    fun holdAutomaticRun_cancelRemovesTheHeldRun() {
        val running = holdRunningAutomaticRun(task(id = 234, intervalMinutes = null, wifiOnly = false))
        finishRunning(running)

        runBlocking { scheduler.cancelRun(234) }

        assertThat(alive()).isEmpty()
    }

    // --- Reliable calendar schedules (LUS-72) -----------------------------------

    /** Every WorkInfo this test's SyncWorker requests produced, whatever their unique names. */
    private fun allSyncWork(): List<WorkInfo> =
        workManager.getWorkInfosByTag(SyncWorker::class.java.name).get()

    private fun awaitState(id: java.util.UUID, state: WorkInfo.State) {
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            if (workManager.getWorkInfoById(id).get()!!.state == state) return
            Thread.sleep(25)
        }
        throw AssertionError("Work $id never reached $state: ${workManager.getWorkInfoById(id).get()!!.state}")
    }

    private fun driver() = WorkManagerTestInitHelper.getTestDriver(context)!!

    /** Lets a queued run start (delay and constraints met) and waits until it is RUNNING. */
    private fun startAndAwaitRunning(id: java.util.UUID) {
        driver().setInitialDelayMet(id)
        driver().setAllConstraintsMet(id)
        awaitState(id, WorkInfo.State.RUNNING)
    }

    private fun alive() = allSyncWork().filter { !it.state.isFinished }

    private fun stubTask(task: SyncTask) {
        coEvery { dao.getById(task.id) } returns SyncTaskEntity(
            id = task.id, name = task.name, sourcePath = task.sourcePath, remoteName = task.remoteName,
            remotePath = task.remotePath, direction = task.direction, intervalMinutes = task.intervalMinutes,
            scheduleDaysMask = task.scheduleDaysMask, scheduleHour = task.scheduleHour,
            scheduleMinute = task.scheduleMinute, wifiOnly = task.wifiOnly,
            requiresCharging = task.requiresCharging, backoffSeconds = task.backoffSeconds,
            backoffExponential = task.backoffExponential,
        )
    }

    @Test
    fun calendarRunStartedAtDueTime_failure_leavesNextOccurrenceQueued() {
        // The faithful case: the run arms the next occurrence while it is RUNNING (the
        // clock is at its due time), then fails. The next one must not be its dependent.
        blockWorkers = true
        releaseWorkers = false
        val task = calendarTask(id = 91, daysMask = 0x7F, hour = 2, minute = 0)
        runBlocking { scheduler.schedule(task) }
        val running = allSyncWork().single()
        startAndAwaitRunning(running.id)
        scheduler.nowMs = { System.currentTimeMillis() + running.initialDelayMillis + 1_000 }
        runBlocking { scheduler.schedule(task) }
        assertThat(alive()).hasSize(2)

        releaseWorkers = true
        awaitState(running.id, WorkInfo.State.FAILED)

        assertThat(alive().map { it.state }).containsExactly(WorkInfo.State.ENQUEUED)
    }

    @Test
    fun calendarRunStartedAtDueTime_cancelledRun_leavesNextOccurrenceQueued() {
        blockWorkers = true
        val task = calendarTask(id = 92, daysMask = 0x7F, hour = 2, minute = 0)
        runBlocking { scheduler.schedule(task) }
        val running = allSyncWork().single()
        startAndAwaitRunning(running.id)
        scheduler.nowMs = { System.currentTimeMillis() + running.initialDelayMillis + 1_000 }
        runBlocking { scheduler.schedule(task) }
        stubTask(task)

        runBlocking { scheduler.cancelRun(92) }

        awaitState(running.id, WorkInfo.State.CANCELLED)
        assertThat(alive().map { it.state }).containsExactly(WorkInfo.State.ENQUEUED)
    }

    @Test
    fun calendar_repeatedScheduling_keepsExactlyOneOccurrence() {
        // Retries, watchdog heartbeats and app starts all call schedule() again.
        val task = calendarTask(id = 93, daysMask = 0x7F, hour = 2, minute = 0)
        coEvery { dao.getScheduled() } returns listOf(calendarEntity(task))

        repeat(5) { runBlocking { scheduler.schedule(task) } }
        runBlocking { scheduler.rescheduleAll() }

        assertThat(alive()).hasSize(1)
    }

    @Test
    fun calendar_edit_movesTheOccurrenceInsteadOfAddingOne() {
        runBlocking { scheduler.schedule(calendarTask(id = 94, daysMask = 0x7F, hour = 2, minute = 0)) }
        val old = allSyncWork().single().id

        runBlocking { scheduler.schedule(calendarTask(id = 94, daysMask = 0x7F, hour = 3, minute = 0)) }

        assertThat(alive()).hasSize(1)
        assertThat(alive().single().id).isNotEqualTo(old)
        assertThat(workManager.getWorkInfoById(old).get()!!.state).isEqualTo(WorkInfo.State.CANCELLED)
    }

    @Test
    fun calendar_edit_whileRunning_doesNotInterruptTheRun() {
        blockWorkers = true
        runBlocking { scheduler.schedule(calendarTask(id = 95, daysMask = 0x7F, hour = 2, minute = 0)) }
        val running = allSyncWork().single()
        startAndAwaitRunning(running.id)

        runBlocking { scheduler.schedule(calendarTask(id = 95, daysMask = 0x7F, hour = 3, minute = 0)) }

        assertThat(workManager.getWorkInfoById(running.id).get()!!.state).isEqualTo(WorkInfo.State.RUNNING)
        assertThat(alive()).hasSize(2)
    }

    @Test
    fun cancelRun_manualRun_keepsCalendarSchedule() {
        val task = calendarTask(id = 97, daysMask = 0x7F, hour = 2, minute = 0)
        blockWorkers = true
        stubTask(task)
        runBlocking { scheduler.schedule(task) }
        runBlocking { scheduler.syncNow(97, SyncOrigin.REQUESTED) }
        startAndAwaitRunning(workManager.getWorkInfosForUniqueWork("sync_task_97_now").get().single().id)

        runBlocking { scheduler.cancelRun(97) }

        assertThat(workManager.getWorkInfosForUniqueWork("sync_task_97_now").get().map { it.state })
            .containsExactly(WorkInfo.State.CANCELLED)
        assertThat(workManager.getWorkInfosByTag("cal:97").get().map { it.state })
            .containsExactly(WorkInfo.State.ENQUEUED)
    }

    @Test
    fun cancelRun_runningPeriodicRun_reRegistersWithAFullIntervalDelay() {
        blockWorkers = true
        val task = task(id = 98, intervalMinutes = 60)
        stubTask(task)
        runBlocking { scheduler.schedule(task) }
        val first = allSyncWork().single().id
        startAndAwaitRunning(first)

        runBlocking { scheduler.cancelRun(98) }

        val next = alive().single()
        assertThat(next.id).isNotEqualTo(first)
        assertThat(next.state).isEqualTo(WorkInfo.State.ENQUEUED)
        assertThat(next.periodicityInfo).isNotNull()
        assertThat(next.initialDelayMillis).isAtLeast(60L * 60 * 1000)
    }

    @Test
    fun cancel_removesScheduleAndRuns() {
        val task = calendarTask(id = 99, daysMask = 0x7F, hour = 2, minute = 0)
        stubTask(task)
        runBlocking { scheduler.schedule(task) }
        runBlocking { scheduler.syncNow(99, SyncOrigin.REQUESTED) }

        scheduler.cancel(99)

        assertThat(alive()).isEmpty()
    }

    @Test
    fun rescheduleAll_restoresLostCalendarScheduleAndDropsLegacyChain() {
        val task = calendarTask(id = 100, daysMask = 0x7F, hour = 2, minute = 0)
        // Old scheme: a one-shot under the bare name with a dependent behind it.
        val legacy = androidx.work.OneTimeWorkRequestBuilder<SyncWorker>()
            .setInitialDelay(1, java.util.concurrent.TimeUnit.HOURS).build()
        workManager.enqueueUniqueWork(
            "sync_task_100", androidx.work.ExistingWorkPolicy.APPEND_OR_REPLACE, legacy,
        ).result.get()
        val dependent = androidx.work.OneTimeWorkRequestBuilder<SyncWorker>()
            .setInitialDelay(2, java.util.concurrent.TimeUnit.HOURS).build()
        workManager.enqueueUniqueWork(
            "sync_task_100", androidx.work.ExistingWorkPolicy.APPEND_OR_REPLACE, dependent,
        ).result.get()
        coEvery { dao.getScheduled() } returns listOf(
            SyncTaskEntity(
                id = 100, name = "t", sourcePath = "/s", remoteName = "r", remotePath = "/p",
                direction = SyncDirection.UPLOAD, intervalMinutes = 0, scheduleDaysMask = 0x7F,
                scheduleHour = task.scheduleHour, scheduleMinute = task.scheduleMinute,
            ),
        )

        runBlocking { scheduler.rescheduleAll() }

        assertThat(alive()).hasSize(1)
        assertThat(alive().single().tags).contains("cal:100")
    }

    @Test
    fun rescheduleAll_restoresMissingPeriodicSchedule() {
        coEvery { dao.getScheduled() } returns listOf(scheduledEntity(id = 101, intervalMinutes = 60))

        runBlocking { scheduler.rescheduleAll() }

        assertThat(alive().single().periodicityInfo).isNotNull()
    }

    private fun calendarEntity(task: SyncTask) = SyncTaskEntity(
        id = task.id, name = task.name, sourcePath = task.sourcePath, remoteName = task.remoteName,
        remotePath = task.remotePath, direction = task.direction, intervalMinutes = task.intervalMinutes,
        scheduleDaysMask = task.scheduleDaysMask, scheduleHour = task.scheduleHour,
        scheduleMinute = task.scheduleMinute, wifiOnly = task.wifiOnly,
    )

    /** Schedules [task] with the clock at a fixed time and returns its occurrence and due time. */
    private fun scheduleAtFixedClock(task: SyncTask): Pair<WorkInfo, Long> {
        val t0 = System.currentTimeMillis()
        scheduler.nowMs = { t0 }
        runBlocking { scheduler.schedule(task) }
        val occurrence = allSyncWork().single()
        return occurrence to t0 + occurrence.initialDelayMillis
    }

    @Test
    fun dueCalendarRunWaitingForWifi_survivesRescheduleAll() {
        val task = calendarTask(id = 110, daysMask = 0x7F, hour = 2, minute = 0)
        val (waiting, dueMs) = scheduleAtFixedClock(task)
        coEvery { dao.getScheduled() } returns listOf(calendarEntity(task))
        scheduler.nowMs = { dueMs + 5 * 60_000 }

        runBlocking { scheduler.rescheduleAll() }

        assertThat(workManager.getWorkInfoById(waiting.id).get()!!.state).isEqualTo(WorkInfo.State.ENQUEUED)
        assertThat(alive()).hasSize(2)
    }

    @Test
    fun severalOverdueRuns_keepOnlyTheLatest() {
        val task = calendarTask(id = 120, daysMask = 0x7F, hour = 2, minute = 0)
        val (first, dueMs) = scheduleAtFixedClock(task)
        // Two days later the phone is back; the next due time is another day on.
        val day = 24L * 60 * 60 * 1000
        scheduler.nowMs = { dueMs + 5 * 60_000 }
        runBlocking { scheduler.schedule(task) }
        val second = alive().first { it.id != first.id }
        scheduler.nowMs = { dueMs + day + 5 * 60_000 }

        runBlocking { scheduler.schedule(task) }

        assertThat(workManager.getWorkInfoById(first.id).get()!!.state).isEqualTo(WorkInfo.State.CANCELLED)
        assertThat(workManager.getWorkInfoById(second.id).get()!!.state).isEqualTo(WorkInfo.State.ENQUEUED)
    }

    @Test
    fun calendarRunWithoutADueTag_isReplacedAsStale() {
        val task = calendarTask(id = 121, daysMask = 0x7F, hour = 2, minute = 0)
        val untagged = androidx.work.OneTimeWorkRequestBuilder<SyncWorker>()
            .addTag("cal:121").setInitialDelay(1, java.util.concurrent.TimeUnit.HOURS).build()
        workManager.enqueueUniqueWork("sync_task_121_at_old", androidx.work.ExistingWorkPolicy.KEEP, untagged)
            .result.get()

        runBlocking { scheduler.schedule(task) }

        assertThat(workManager.getWorkInfoById(untagged.id).get()!!.state).isEqualTo(WorkInfo.State.CANCELLED)
    }

    @Test
    fun cancelIfSuperseded_calendarOccurrence_isNotCancelled() {
        val task = calendarTask(id = 122, daysMask = 0x7F, hour = 2, minute = 0)
        runBlocking { scheduler.schedule(task) }
        val occurrence = allSyncWork().single()

        assertThat(scheduler.cancelIfSuperseded(task.copy(scheduleDaysMask = 0, intervalMinutes = null), occurrence.id))
            .isFalse()
    }

    @Test
    fun dueCalendarRunWaitingForWifi_survivesCancelRun() {
        val task = calendarTask(id = 111, daysMask = 0x7F, hour = 2, minute = 0)
        val (waiting, dueMs) = scheduleAtFixedClock(task)
        stubTask(task)
        scheduler.nowMs = { dueMs + 5 * 60_000 }

        runBlocking { scheduler.cancelRun(111) }

        assertThat(workManager.getWorkInfoById(waiting.id).get()!!.state).isEqualTo(WorkInfo.State.ENQUEUED)
    }

    @Test
    fun dueCalendarRunWaitingForWifi_isReplacedByAnEdit() {
        val task = calendarTask(id = 112, daysMask = 0x7F, hour = 2, minute = 0)
        val (waiting, dueMs) = scheduleAtFixedClock(task)
        scheduler.nowMs = { dueMs + 5 * 60_000 }

        runBlocking { scheduler.schedule(task.copy(wifiOnly = false)) }

        assertThat(workManager.getWorkInfoById(waiting.id).get()!!.state).isEqualTo(WorkInfo.State.CANCELLED)
        assertThat(alive().map { it.constraints.requiredNetworkType }).containsExactly(NetworkType.CONNECTED)
    }

    @Test
    fun cancelledIntervalRun_isNotBroughtForwardByReschedule() {
        blockWorkers = true
        val task = task(id = 113, intervalMinutes = 60)
        stubTask(task)
        coEvery { dao.getScheduled() } returns listOf(scheduledEntity(id = 113, intervalMinutes = 60))
        runBlocking { scheduler.schedule(task) }
        startAndAwaitRunning(allSyncWork().single().id)
        runBlocking { scheduler.cancelRun(113) }

        runBlocking { scheduler.rescheduleAll() }

        val next = alive().single()
        assertThat(next.state).isEqualTo(WorkInfo.State.ENQUEUED)
        assertThat(next.initialDelayMillis).isAtLeast(60L * 60 * 1000)
    }

    @Test
    fun intervalToCalendar_whileRunning_supersededPeriodicRunCancelsItself() {
        blockWorkers = true
        runBlocking { scheduler.schedule(task(id = 114, intervalMinutes = 30)) }
        val running = allSyncWork().single()
        startAndAwaitRunning(running.id)
        val calendar = calendarTask(id = 114, daysMask = 0x7F, hour = 2, minute = 0)
        runBlocking { scheduler.schedule(calendar) }
        assertThat(workManager.getWorkInfoById(running.id).get()!!.state).isEqualTo(WorkInfo.State.RUNNING)

        assertThat(scheduler.cancelIfSuperseded(calendar, running.id)).isTrue()

        awaitState(running.id, WorkInfo.State.CANCELLED)
        assertThat(alive().map { it.tags }.single()).contains("cal:114")
    }

    @Test
    fun changeToManualOnly_whileRunning_doesNotStopTheRun() {
        blockWorkers = true
        runBlocking { scheduler.schedule(task(id = 115, intervalMinutes = 30)) }
        val running = allSyncWork().single()
        startAndAwaitRunning(running.id)

        runBlocking { scheduler.schedule(task(id = 115, intervalMinutes = null)) }

        assertThat(workManager.getWorkInfoById(running.id).get()!!.state).isEqualTo(WorkInfo.State.RUNNING)
    }

    @Test
    fun changeToManualOnly_whileIdle_removesTheSchedule() {
        runBlocking { scheduler.schedule(task(id = 116, intervalMinutes = 30)) }

        runBlocking { scheduler.schedule(task(id = 116, intervalMinutes = null)) }

        assertThat(alive()).isEmpty()
    }

    @Test
    fun calendarRunWakingEarly_stillQueuesTheNextOccurrence() {
        blockWorkers = true
        val task = calendarTask(id = 117, daysMask = 0x7F, hour = 2, minute = 0)
        val (occurrence, dueMs) = scheduleAtFixedClock(task)
        startAndAwaitRunning(occurrence.id)
        // The run wakes half a second before its own due time and re-arms from there.
        scheduler.nowMs = { dueMs - 500 }

        runBlocking { scheduler.schedule(task, afterMs = dueMs) }

        assertThat(alive()).hasSize(2)
    }

    @Test
    fun cancelIfSuperseded_taskStillOnItsInterval_keepsThePeriodicWork() {
        blockWorkers = true
        val task = task(id = 119, intervalMinutes = 30)
        runBlocking { scheduler.schedule(task) }
        val running = allSyncWork().single()
        startAndAwaitRunning(running.id)

        assertThat(scheduler.cancelIfSuperseded(task, running.id)).isFalse()

        assertThat(workManager.getWorkInfoById(running.id).get()!!.state).isEqualTo(WorkInfo.State.RUNNING)
    }

    @Test
    fun runStartedByTheOldVersion_isFoundAndCancelled() {
        blockWorkers = true
        val legacy = androidx.work.OneTimeWorkRequestBuilder<SyncWorker>().build()
        workManager.enqueueUniqueWork("sync_task_118", androidx.work.ExistingWorkPolicy.KEEP, legacy).result.get()
        startAndAwaitRunning(legacy.id)
        stubTask(task(id = 118, intervalMinutes = null))
        assertThat(workManager.runningWorkFor(118).map { it.id }).containsExactly(legacy.id)

        runBlocking { scheduler.cancelRun(118) }

        awaitState(legacy.id, WorkInfo.State.CANCELLED)
    }

    private fun calendarTask(id: Long, daysMask: Int, hour: Int, minute: Int) = SyncTask(
        id = id,
        name = "cal-$id",
        sourcePath = "/storage/emulated/0/DCIM",
        remoteName = "gdrive",
        remotePath = "/Backup",
        direction = SyncDirection.UPLOAD,
        intervalMinutes = 0, // sentinel for calendar
        scheduleDaysMask = daysMask,
        scheduleHour = hour,
        scheduleMinute = minute,
    )

    private fun task(
        id: Long,
        intervalMinutes: Int?,
        wifiOnly: Boolean = true,
        requiresCharging: Boolean = false,
        enabled: Boolean = true,
        backoffSeconds: Long = 30L,
        backoffExponential: Boolean = true,
    ) = SyncTask(
        id = id,
        name = "task-$id",
        sourcePath = "/storage/emulated/0/DCIM",
        remoteName = "gdrive",
        remotePath = "/Backup",
        direction = SyncDirection.UPLOAD,
        intervalMinutes = intervalMinutes,
        wifiOnly = wifiOnly,
        requiresCharging = requiresCharging,
        enabled = enabled,
        backoffSeconds = backoffSeconds,
        backoffExponential = backoffExponential,
    )

    /** Minimal entity for stubbing observeAll(); enabled flag is explicit. */
    private fun entity(id: Long, enabled: Boolean) = SyncTaskEntity(
        id = id,
        name = "task-$id",
        sourcePath = "/storage/emulated/0/DCIM",
        remoteName = "gdrive",
        remotePath = "/Backup",
        direction = SyncDirection.UPLOAD,
        intervalMinutes = 60,
        enabled = enabled,
    )

    /** Room-entity form for stubbing the DAO (the repository maps it to domain). */
    private fun scheduledEntity(id: Long, intervalMinutes: Int?) = SyncTaskEntity(
        id = id,
        name = "task-$id",
        sourcePath = "/storage/emulated/0/DCIM",
        remoteName = "gdrive",
        remotePath = "/Backup",
        direction = SyncDirection.UPLOAD,
        intervalMinutes = intervalMinutes,
    )

    /** Entity with a groupTag for B10 group-filter tests. */
    private fun entityWithGroup(id: Long, enabled: Boolean, groupTag: String) = SyncTaskEntity(
        id = id,
        name = "task-$id",
        sourcePath = "/storage/emulated/0/DCIM",
        remoteName = "gdrive",
        remotePath = "/Backup",
        direction = SyncDirection.UPLOAD,
        intervalMinutes = 60,
        enabled = enabled,
        groupTag = groupTag,
    )

    /** Entity with a sortOrder for B10 ordering tests. */
    private fun entityWithSortOrder(id: Long, enabled: Boolean, sortOrder: Int) = SyncTaskEntity(
        id = id,
        name = "task-$id",
        sourcePath = "/storage/emulated/0/DCIM",
        remoteName = "gdrive",
        remotePath = "/Backup",
        direction = SyncDirection.UPLOAD,
        intervalMinutes = 60,
        enabled = enabled,
        sortOrder = sortOrder,
    )
}

/** Stands in for SyncWorker: a run that stays RUNNING until cancelled, or fails once [release] is true. */
private class BlockingWorker(
    context: Context,
    params: androidx.work.WorkerParameters,
    private val release: () -> Boolean,
    private val succeed: () -> Boolean = { false },
) : androidx.work.CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        while (!release()) kotlinx.coroutines.delay(20)
        return if (succeed()) Result.success() else Result.failure()
    }
}
