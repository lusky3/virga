package app.lusk.virga.feature.sync

import android.content.Context
import app.lusk.virga.core.common.model.SyncDirection
import app.lusk.virga.core.common.model.SyncStatus
import app.lusk.virga.core.data.ConflictRepository
import app.lusk.virga.core.data.SyncHistoryRepository
import app.lusk.virga.core.data.StatsRepository
import app.lusk.virga.core.data.SyncTaskRepository
import app.lusk.virga.core.common.model.Conflict
import app.lusk.virga.core.common.model.LifetimeStats
import app.lusk.virga.core.common.model.SyncRun
import app.lusk.virga.core.common.model.SyncTask
import app.lusk.virga.sync.SyncProgressMonitor
import app.lusk.virga.sync.SyncCondition
import app.lusk.virga.sync.SyncOrigin
import app.lusk.virga.sync.SyncScheduler
import com.google.common.truth.Truth.assertThat
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension

@OptIn(ExperimentalCoroutinesApi::class)
class SyncTasksViewModelTest {

    @JvmField
    @RegisterExtension
    val mainDispatcher = MainDispatcherExtension()

    private val tasksFlow = MutableStateFlow<List<SyncTask>>(emptyList())
    private val runsFlow = MutableStateFlow<List<SyncRun>>(emptyList())
    private val taskRepository: SyncTaskRepository = mockk(relaxed = true) {
        every { tasks } returns tasksFlow
        coEvery { getTask(any()) } answers { tasksFlow.value.firstOrNull { it.id == firstArg<Long>() } }
    }
    private val historyRepository: SyncHistoryRepository = mockk(relaxed = true) {
        every { recentRuns } returns runsFlow
    }
    private val conflictsFlow = MutableStateFlow<List<Conflict>>(emptyList())
    private val conflictRepository: ConflictRepository = mockk(relaxed = true) {
        every { unresolved } returns conflictsFlow
    }
    private val statsFlow = MutableStateFlow(LifetimeStats())
    private val statsRepository: StatsRepository = mockk(relaxed = true) {
        every { stats } returns statsFlow
    }
    private val scheduler: SyncScheduler = mockk(relaxed = true) {
        every { unmetConditions(any()) } returns emptySet()
    }
    private val waitingFlow = MutableStateFlow<Set<Long>>(emptySet())
    private val progressMonitor: SyncProgressMonitor = mockk(relaxed = true) {
        every { progressFor(any()) } returns flowOf(null)
        every { waitingTaskIds() } returns waitingFlow
        every { retryingTaskIds() } returns kotlinx.coroutines.flow.flowOf(emptySet())
    }
    // Resolve the snackbar message resources to their English text so the
    // message-content assertions below stay meaningful.
    private val context: Context = mockk(relaxed = true) {
        every { getString(R.string.sync_tasks_msg_task_duplicated) } returns "Task duplicated"
        every { getString(R.string.sync_tasks_msg_no_enabled_tasks) } returns "No enabled tasks"
    }

    private fun viewModel() =
        SyncTasksViewModel(context, taskRepository, historyRepository, conflictRepository, statsRepository, scheduler, progressMonitor)

    // --- deriveHomeStatus ---------------------------------------------------

    @Test
    fun homeStatus_noTasks_isIdle() {
        assertThat(deriveHomeStatus(emptyList(), emptyMap()))
            .isEqualTo(HomeStatus.Idle)
    }

    @Test
    fun homeStatus_taskWithNoRun_isIdle() {
        val status = deriveHomeStatus(listOf(task(id = 1)), emptyMap())
        assertThat(status).isEqualTo(HomeStatus.Idle)
    }

    @Test
    fun homeStatus_runningBeatsFailed() {
        val tasks = listOf(task(id = 1), task(id = 2))
        val runs = mapOf(
            1L to run(id = 1, taskId = 1, status = SyncStatus.RUNNING),
            2L to run(id = 2, taskId = 2, status = SyncStatus.FAILED),
        )
        assertThat(deriveHomeStatus(tasks, runs)).isEqualTo(HomeStatus.Running)
    }

    @Test
    fun homeStatus_onlyFailed_isNeedsAttentionWithCount() {
        val tasks = listOf(task(id = 1), task(id = 2), task(id = 3))
        val runs = mapOf(
            1L to run(id = 1, taskId = 1, status = SyncStatus.FAILED),
            2L to run(id = 2, taskId = 2, status = SyncStatus.FAILED),
            3L to run(id = 3, taskId = 3, status = SyncStatus.SUCCESS),
        )
        assertThat(deriveHomeStatus(tasks, runs))
            .isEqualTo(HomeStatus.NeedsAttention(2))
    }

    @Test
    fun homeStatus_success_isUpToDateWithMostRecentEndTime() {
        val tasks = listOf(task(id = 1), task(id = 2))
        val runs = mapOf(
            1L to run(id = 1, taskId = 1, status = SyncStatus.SUCCESS, endedAt = 5_000L),
            2L to run(id = 2, taskId = 2, status = SyncStatus.SUCCESS, endedAt = 9_000L),
        )
        assertThat(deriveHomeStatus(tasks, runs))
            .isEqualTo(HomeStatus.UpToDate(9_000L))
    }

    @Test
    fun homeStatus_successWithoutEndTime_fallsBackToStartTime() {
        val tasks = listOf(task(id = 1))
        val runs = mapOf(1L to run(id = 1, taskId = 1, status = SyncStatus.SUCCESS, startedAt = 7_000L))
        assertThat(deriveHomeStatus(tasks, runs))
            .isEqualTo(HomeStatus.UpToDate(7_000L))
    }

    @Test
    fun homeStatus_cancelledNeverSucceeded_isIdleNotUpToDate() {
        // H1 regression: a cancelled-only task must NOT report "Everything's backed up".
        val tasks = listOf(task(id = 1))
        val runs = mapOf(1L to run(id = 1, taskId = 1, status = SyncStatus.CANCELLED))
        assertThat(deriveHomeStatus(tasks, runs)).isEqualTo(HomeStatus.Idle)
    }

    // --- pre-existing tests -------------------------------------------------

    @Test
    fun syncNow_delegatesToScheduler() = runTest(mainDispatcher.dispatcher) {
        tasksFlow.value = listOf(task(id = 42))
        viewModel().syncNow(taskId = 42L)
        advanceUntilIdle()

        coVerify(exactly = 1) { scheduler.syncNow(42L, SyncOrigin.REQUESTED) }
    }

    @Test
    fun syncNow_conditionNotMet_asksFirstAndStartsNothing() = runTest(mainDispatcher.dispatcher) {
        tasksFlow.value = listOf(task(id = 42))
        every { scheduler.unmetConditions(any()) } returns setOf(SyncCondition.WIFI)
        val vm = viewModel()

        vm.syncNow(taskId = 42L)
        advanceUntilIdle()

        assertThat(vm.pendingSync.value).isEqualTo(PendingSync(listOf(42L), setOf(SyncCondition.WIFI)))
        coVerify(exactly = 0) { scheduler.syncNow(any(), any()) }
    }

    @Test
    fun confirmPendingSync_runsOnceOverridingTheSettings() = runTest(mainDispatcher.dispatcher) {
        tasksFlow.value = listOf(task(id = 42))
        every { scheduler.unmetConditions(any()) } returns setOf(SyncCondition.CHARGING)
        val vm = viewModel()
        vm.syncNow(taskId = 42L)
        advanceUntilIdle()

        vm.confirmPendingSync()
        advanceUntilIdle()

        coVerify(exactly = 1) { scheduler.syncNow(42L, SyncOrigin.OVERRIDE) }
        coVerify(exactly = 0) { scheduler.syncNow(any(), SyncOrigin.REQUESTED) }
        coVerify(exactly = 0) { scheduler.schedule(any(), any()) }
        assertThat(vm.pendingSync.value).isNull()
    }

    @Test
    fun dismissPendingSync_startsNothing() = runTest(mainDispatcher.dispatcher) {
        tasksFlow.value = listOf(task(id = 42))
        every { scheduler.unmetConditions(any()) } returns setOf(SyncCondition.WIFI)
        val vm = viewModel()
        vm.syncNow(taskId = 42L)
        advanceUntilIdle()

        vm.dismissPendingSync()
        advanceUntilIdle()

        assertThat(vm.pendingSync.value).isNull()
        coVerify(exactly = 0) { scheduler.syncNow(any(), any()) }
    }

    @Test
    fun syncAllEnabled_conditionsNotMetForSeveralTasks_asksOnceForAll() = runTest(mainDispatcher.dispatcher) {
        tasksFlow.value = listOf(task(id = 1), task(id = 2), task(id = 3, enabled = false))
        every { scheduler.unmetConditions(any()) } returns setOf(SyncCondition.WIFI)
        val vm = viewModel()

        vm.syncAllEnabled()
        advanceUntilIdle()

        assertThat(vm.pendingSync.value?.taskIds).containsExactly(1L, 2L)
        coVerify(exactly = 0) { scheduler.syncAllEnabled(any()) }

        vm.confirmPendingSync()
        advanceUntilIdle()

        // A confirmed "Sync all" still goes through syncAll, keeping its tag and order.
        coVerify(exactly = 1) { scheduler.syncAllEnabled(SyncOrigin.OVERRIDE) }
        coVerify(exactly = 0) { scheduler.syncNow(any(), any()) }
    }

    @Test
    fun bulkRun_conditionsNotMetForSeveralTasks_asksOnce() = runTest(mainDispatcher.dispatcher) {
        tasksFlow.value = listOf(task(id = 1), task(id = 2))
        every { scheduler.unmetConditions(any()) } returns setOf(SyncCondition.CHARGING)
        val vm = viewModel()
        vm.toggleSelection(1L)
        vm.toggleSelection(2L)

        vm.bulkRun()
        advanceUntilIdle()

        assertThat(vm.pendingSync.value?.taskIds).containsExactly(1L, 2L)
        coVerify(exactly = 0) { scheduler.syncNow(any(), any()) }
    }

    @Test
    fun uiState_listsTasksWhoseSyncIsWaiting() = runTest(mainDispatcher.dispatcher) {
        val vm = viewModel()
        val job = backgroundScope.launch { vm.uiState.collect {} }
        waitingFlow.value = setOf(7L)
        advanceUntilIdle()

        assertThat(vm.uiState.value.waitingIds).containsExactly(7L)
        job.cancel()
    }

    @Test
    fun setEnabled_savesUpdatedCopyAndReschedules() = runTest(mainDispatcher.dispatcher) {
        val task = task(id = 1, enabled = true)

        viewModel().setEnabled(task, enabled = false)
        advanceUntilIdle()

        coVerifyOrder {
            taskRepository.save(match<SyncTask> { it.id == 1L && !it.enabled })
            scheduler.schedule(match<SyncTask> { it.id == 1L && !it.enabled })
        }
    }

    @Test
    fun delete_cancelsBeforeRemoving() = runTest(mainDispatcher.dispatcher) {
        val task = task(id = 5)

        viewModel().delete(task)
        advanceUntilIdle()

        coVerifyOrder {
            scheduler.cancel(5L)
            taskRepository.delete(task)
        }
    }

    @Test
    fun uiState_reflectsRepositoryTasks() = runTest(mainDispatcher.dispatcher) {
        val vm = viewModel()
        val job = backgroundScope.launch { vm.uiState.collect { } }
        tasksFlow.value = listOf(task(id = 1), task(id = 2))
        advanceUntilIdle()

        assertThat(vm.uiState.value.tasks.map { it.id }).containsExactly(1L, 2L).inOrder()
        assertThat(vm.uiState.value.loading).isFalse()
        job.cancel()
    }

    // --- search filter ------------------------------------------------------

    @Test
    fun setSearch_matchesTaskName() = runTest(mainDispatcher.dispatcher) {
        val vm = viewModel()
        val job = backgroundScope.launch { vm.uiState.collect {} }
        tasksFlow.value = listOf(task(id = 1, name = "Photos"), task(id = 2, name = "Music"))
        advanceUntilIdle()

        vm.setSearch("phot")
        advanceUntilIdle()

        assertThat(vm.uiState.value.tasks.map { it.name }).containsExactly("Photos")
        job.cancel()
    }

    @Test
    fun setSearch_matchesRemoteName() = runTest(mainDispatcher.dispatcher) {
        val vm = viewModel()
        val job = backgroundScope.launch { vm.uiState.collect {} }
        tasksFlow.value = listOf(
            task(id = 1, name = "T1", remoteName = "gdrive"),
            task(id = 2, name = "T2", remoteName = "dropbox"),
        )
        advanceUntilIdle()

        vm.setSearch("drop")
        advanceUntilIdle()

        assertThat(vm.uiState.value.tasks.map { it.id }).containsExactly(2L)
        job.cancel()
    }

    @Test
    fun setSearch_matchesSourcePath() = runTest(mainDispatcher.dispatcher) {
        val vm = viewModel()
        val job = backgroundScope.launch { vm.uiState.collect {} }
        tasksFlow.value = listOf(
            task(id = 1, name = "T1", sourcePath = "/sdcard/DCIM"),
            task(id = 2, name = "T2", sourcePath = "/sdcard/Music"),
        )
        advanceUntilIdle()

        vm.setSearch("DCIM")
        advanceUntilIdle()

        assertThat(vm.uiState.value.tasks.map { it.id }).containsExactly(1L)
        job.cancel()
    }

    @Test
    fun setSearch_isCaseInsensitive() = runTest(mainDispatcher.dispatcher) {
        val vm = viewModel()
        val job = backgroundScope.launch { vm.uiState.collect {} }
        tasksFlow.value = listOf(task(id = 1, name = "Photos"))
        advanceUntilIdle()

        vm.setSearch("PHOTOS")
        advanceUntilIdle()

        assertThat(vm.uiState.value.tasks).hasSize(1)
        job.cancel()
    }

    @Test
    fun setSearch_blankQueryReturnsAllTasks() = runTest(mainDispatcher.dispatcher) {
        val vm = viewModel()
        val job = backgroundScope.launch { vm.uiState.collect {} }
        tasksFlow.value = listOf(task(id = 1), task(id = 2))
        advanceUntilIdle()
        vm.setSearch("nomatch")
        advanceUntilIdle()
        assertThat(vm.uiState.value.tasks).isEmpty()

        vm.setSearch("")
        advanceUntilIdle()

        assertThat(vm.uiState.value.tasks).hasSize(2)
        job.cancel()
    }

    // --- TaskFilter ---------------------------------------------------------

    @Test
    fun filterAll_showsAllTasks() = runTest(mainDispatcher.dispatcher) {
        val vm = viewModel()
        val job = backgroundScope.launch { vm.uiState.collect {} }
        tasksFlow.value = listOf(task(id = 1, enabled = true), task(id = 2, enabled = false))
        advanceUntilIdle()

        vm.setFilter(TaskFilter.ALL)
        advanceUntilIdle()

        assertThat(vm.uiState.value.tasks).hasSize(2)
        job.cancel()
    }

    @Test
    fun filterEnabled_showsOnlyEnabledTasks() = runTest(mainDispatcher.dispatcher) {
        val vm = viewModel()
        val job = backgroundScope.launch { vm.uiState.collect {} }
        tasksFlow.value = listOf(task(id = 1, enabled = true), task(id = 2, enabled = false))
        advanceUntilIdle()

        vm.setFilter(TaskFilter.ENABLED)
        advanceUntilIdle()

        assertThat(vm.uiState.value.tasks.map { it.id }).containsExactly(1L)
        job.cancel()
    }

    @Test
    fun filterFailing_showsOnlyTasksWithFailedLatestRun() = runTest(mainDispatcher.dispatcher) {
        val vm = viewModel()
        val job = backgroundScope.launch { vm.uiState.collect {} }
        tasksFlow.value = listOf(task(id = 1), task(id = 2))
        runsFlow.value = listOf(
            run(id = 10, taskId = 1, status = SyncStatus.FAILED),
            run(id = 11, taskId = 2, status = SyncStatus.SUCCESS),
        )
        advanceUntilIdle()

        vm.setFilter(TaskFilter.FAILING)
        advanceUntilIdle()

        assertThat(vm.uiState.value.tasks.map { it.id }).containsExactly(1L)
        job.cancel()
    }

    @Test
    fun filterScheduled_showsTasksWithIntervalOrCalendarSchedule() = runTest(mainDispatcher.dispatcher) {
        val vm = viewModel()
        val job = backgroundScope.launch { vm.uiState.collect {} }
        tasksFlow.value = listOf(
            // interval-scheduled
            task(id = 1, intervalMinutes = 60, scheduleDaysMask = 0),
            // not scheduled at all
            task(id = 2, intervalMinutes = null, scheduleDaysMask = 0),
            // calendar-scheduled: intervalMinutes is null but a day-of-week mask is set (L1)
            task(id = 3, intervalMinutes = null, scheduleDaysMask = 0b0000010),
        )
        advanceUntilIdle()

        vm.setFilter(TaskFilter.SCHEDULED)
        advanceUntilIdle()

        assertThat(vm.uiState.value.tasks.map { it.id }).containsExactly(1L, 3L)
        job.cancel()
    }

    @Test
    fun clearSearchAndFilters_resetsQueryAndFilter_andRestoresAllTasks() = runTest(mainDispatcher.dispatcher) {
        val vm = viewModel()
        val job = backgroundScope.launch { vm.uiState.collect {} }
        tasksFlow.value = listOf(task(id = 1, name = "Photos"), task(id = 2, name = "Music"))
        advanceUntilIdle()

        vm.setSearch("no-match")
        vm.setFilter(TaskFilter.FAILING)
        advanceUntilIdle()
        assertThat(vm.uiState.value.tasks).isEmpty()
        assertThat(vm.uiState.value.isFiltered).isTrue()

        vm.clearSearchAndFilters()
        advanceUntilIdle()

        assertThat(vm.uiState.value.searchQuery).isEmpty()
        assertThat(vm.uiState.value.activeFilter).isEqualTo(TaskFilter.ALL)
        assertThat(vm.uiState.value.isFiltered).isFalse()
        assertThat(vm.uiState.value.tasks.map { it.id }).containsExactly(1L, 2L)
        job.cancel()
    }

    @Test
    fun clearSearchAndFilters_preservesSortOrder() = runTest(mainDispatcher.dispatcher) {
        val vm = viewModel()
        val job = backgroundScope.launch { vm.uiState.collect {} }
        tasksFlow.value = listOf(task(id = 1, name = "Zebra"), task(id = 2, name = "Alpha"))
        advanceUntilIdle()

        vm.setSort(TaskSortOrder.NAME)
        vm.setFilter(TaskFilter.FAILING)
        advanceUntilIdle()

        vm.clearSearchAndFilters()
        advanceUntilIdle()

        assertThat(vm.uiState.value.sortOrder).isEqualTo(TaskSortOrder.NAME)
        assertThat(vm.uiState.value.tasks.map { it.name }).containsExactly("Alpha", "Zebra").inOrder()
        job.cancel()
    }

    // --- TaskSortOrder ------------------------------------------------------

    @Test
    fun sortByName_sortsAlphabeticallyAscending() = runTest(mainDispatcher.dispatcher) {
        val vm = viewModel()
        val job = backgroundScope.launch { vm.uiState.collect {} }
        tasksFlow.value = listOf(task(id = 1, name = "Zebra"), task(id = 2, name = "Alpha"))
        advanceUntilIdle()

        vm.setSort(TaskSortOrder.NAME)
        advanceUntilIdle()

        assertThat(vm.uiState.value.tasks.map { it.name }).containsExactly("Alpha", "Zebra").inOrder()
        job.cancel()
    }

    @Test
    fun sortByLastRun_mostRecentRunFirst() = runTest(mainDispatcher.dispatcher) {
        val vm = viewModel()
        val job = backgroundScope.launch { vm.uiState.collect {} }
        tasksFlow.value = listOf(task(id = 1), task(id = 2))
        runsFlow.value = listOf(
            run(id = 10, taskId = 1, startedAt = 1000L),
            run(id = 11, taskId = 2, startedAt = 9000L),
        )
        advanceUntilIdle()

        vm.setSort(TaskSortOrder.LAST_RUN)
        advanceUntilIdle()

        assertThat(vm.uiState.value.tasks.map { it.id }).containsExactly(2L, 1L).inOrder()
        job.cancel()
    }

    @Test
    fun sortByLastRun_tasksWithNoRunSortLast() = runTest(mainDispatcher.dispatcher) {
        val vm = viewModel()
        val job = backgroundScope.launch { vm.uiState.collect {} }
        tasksFlow.value = listOf(task(id = 1), task(id = 2))
        runsFlow.value = listOf(run(id = 10, taskId = 1, startedAt = 5000L))
        advanceUntilIdle()

        vm.setSort(TaskSortOrder.LAST_RUN)
        advanceUntilIdle()

        assertThat(vm.uiState.value.tasks.map { it.id }).containsExactly(1L, 2L).inOrder()
        job.cancel()
    }

    @Test
    fun sortByStatus_failingBeforeRunningBeforeOther() = runTest(mainDispatcher.dispatcher) {
        val vm = viewModel()
        val job = backgroundScope.launch { vm.uiState.collect {} }
        tasksFlow.value = listOf(task(id = 1), task(id = 2), task(id = 3))
        runsFlow.value = listOf(
            run(id = 10, taskId = 1, status = SyncStatus.SUCCESS),
            run(id = 11, taskId = 2, status = SyncStatus.RUNNING),
            run(id = 12, taskId = 3, status = SyncStatus.FAILED),
        )
        advanceUntilIdle()

        vm.setSort(TaskSortOrder.STATUS)
        advanceUntilIdle()

        assertThat(vm.uiState.value.tasks.map { it.id }).containsExactly(3L, 2L, 1L).inOrder()
        job.cancel()
    }

    // --- Selection ----------------------------------------------------------

    @Test
    fun toggleSelection_addsIdToSelectedSet() = runTest(mainDispatcher.dispatcher) {
        val vm = viewModel()
        val job = backgroundScope.launch { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.toggleSelection(7L)
        advanceUntilIdle()

        assertThat(vm.uiState.value.selectedIds).containsExactly(7L)
        job.cancel()
    }

    @Test
    fun toggleSelection_removesIdWhenAlreadySelected() = runTest(mainDispatcher.dispatcher) {
        val vm = viewModel()
        val job = backgroundScope.launch { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.toggleSelection(7L)
        vm.toggleSelection(7L)
        advanceUntilIdle()

        assertThat(vm.uiState.value.selectedIds).isEmpty()
        job.cancel()
    }

    @Test
    fun clearSelection_emptiesSelectedIds() = runTest(mainDispatcher.dispatcher) {
        val vm = viewModel()
        val job = backgroundScope.launch { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.toggleSelection(1L)
        vm.toggleSelection(2L)
        vm.clearSelection()
        advanceUntilIdle()

        assertThat(vm.uiState.value.selectedIds).isEmpty()
        job.cancel()
    }

    // --- Bulk actions -------------------------------------------------------

    @Test
    fun bulkRun_schedulesEachSelectedIdAndClearsSelection() = runTest(mainDispatcher.dispatcher) {
        val vm = viewModel()
        val job = backgroundScope.launch { vm.uiState.collect {} }
        advanceUntilIdle()

        tasksFlow.value = listOf(task(id = 1), task(id = 2))
        vm.toggleSelection(1L)
        vm.toggleSelection(2L)
        vm.bulkRun()
        advanceUntilIdle()

        coVerify(exactly = 1) { scheduler.syncNow(1L, SyncOrigin.REQUESTED) }
        coVerify(exactly = 1) { scheduler.syncNow(2L, SyncOrigin.REQUESTED) }
        assertThat(vm.uiState.value.selectedIds).isEmpty()
        job.cancel()
    }

    @Test
    fun bulkSetEnabled_savesAndSchedulesEachTaskAndClearsSelection() = runTest(mainDispatcher.dispatcher) {
        val taskA = task(id = 1, enabled = false)
        val taskB = task(id = 2, enabled = false)
        coEvery { taskRepository.getTask(1L) } returns taskA
        coEvery { taskRepository.getTask(2L) } returns taskB
        val vm = viewModel()
        val job = backgroundScope.launch { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.toggleSelection(1L)
        vm.toggleSelection(2L)
        vm.bulkSetEnabled(true)
        advanceUntilIdle()

        coVerifyOrder {
            taskRepository.save(match<SyncTask> { it.id == 1L && it.enabled })
            scheduler.schedule(match<SyncTask> { it.id == 1L && it.enabled })
        }
        coVerifyOrder {
            taskRepository.save(match<SyncTask> { it.id == 2L && it.enabled })
            scheduler.schedule(match<SyncTask> { it.id == 2L && it.enabled })
        }
        assertThat(vm.uiState.value.selectedIds).isEmpty()
        job.cancel()
    }

    @Test
    fun confirmBulkDelete_cancelsAndDeletesEachTaskAndClearsSelection() = runTest(mainDispatcher.dispatcher) {
        val taskA = task(id = 3)
        val taskB = task(id = 4)
        coEvery { taskRepository.getTask(3L) } returns taskA
        coEvery { taskRepository.getTask(4L) } returns taskB
        val vm = viewModel()
        val job = backgroundScope.launch { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.toggleSelection(3L)
        vm.toggleSelection(4L)
        vm.confirmBulkDelete()
        advanceUntilIdle()

        verify(exactly = 1) { scheduler.cancel(3L) }
        verify(exactly = 1) { scheduler.cancel(4L) }
        assertThat(vm.uiState.value.selectedIds).isEmpty()
        job.cancel()
    }

    // --- Duplicate ----------------------------------------------------------

    @Test
    fun duplicate_savesNewEntityWithIdZeroAndCopySuffix() = runTest(mainDispatcher.dispatcher) {
        val original = task(id = 5, name = "Photos")

        viewModel().duplicate(original)
        advanceUntilIdle()

        coVerifyOrder {
            taskRepository.save(match<SyncTask> { it.id == 0L && it.name == "Photos copy" })
        }
    }

    @Test
    fun duplicate_postsTaskDuplicatedMessage() = runTest(mainDispatcher.dispatcher) {
        val vm = viewModel()
        val job = backgroundScope.launch { vm.uiState.collect {} }

        vm.duplicate(task(id = 1))
        advanceUntilIdle()

        assertThat(vm.uiState.value.message).isEqualTo("Task duplicated")
        job.cancel()
    }

    // --- cancel run / cancel all keep the schedule --------------------------

    @Test
    fun cancelSync_cancelsRunOnly() = runTest(mainDispatcher.dispatcher) {
        viewModel().cancelSync(9L)
        advanceUntilIdle()

        coVerify(exactly = 1) { scheduler.cancelRun(9L) }
        verify(exactly = 0) { scheduler.cancel(any()) }
    }

    @Test
    fun cancelAllRuns_delegatesToScheduler() = runTest(mainDispatcher.dispatcher) {
        viewModel().cancelAllRuns()
        advanceUntilIdle()

        coVerify(exactly = 1) { scheduler.cancelAllRuns() }
        coVerify(exactly = 0) { scheduler.syncAllEnabled(any()) }
    }

    // --- syncAllEnabled -----------------------------------------------------

    @Test
    fun syncAllEnabled_delegatesToSchedulerAndMessagesFromCount() = runTest(mainDispatcher.dispatcher) {
        // Enabled-only filtering now lives in SyncScheduler.syncAllEnabled (covered by
        // SyncSchedulerTest); the VM delegates and messages off the returned count.
        tasksFlow.value = listOf(task(id = 1), task(id = 2))
        coEvery { scheduler.syncAllEnabled(SyncOrigin.REQUESTED) } returns 2
        val vm = viewModel()
        val job = backgroundScope.launch { vm.uiState.collect {} }

        vm.syncAllEnabled()
        advanceUntilIdle()

        coVerify(exactly = 1) { scheduler.syncAllEnabled(SyncOrigin.REQUESTED) }
        coVerify(exactly = 0) { scheduler.syncNow(any(), any()) }
        // count > 0 → the "syncing N" message, not the empty-state message.
        assertThat(vm.uiState.value.message).isNotEqualTo("No enabled tasks")
        job.cancel()
    }

    @Test
    fun syncAllEnabled_whenNoEnabledTasks_postsNoEnabledTasksMessage() = runTest(mainDispatcher.dispatcher) {
        tasksFlow.value = listOf(task(id = 1, enabled = false))
        val vm = viewModel()
        val job = backgroundScope.launch { vm.uiState.collect {} }

        vm.syncAllEnabled()
        advanceUntilIdle()

        assertThat(vm.uiState.value.message).isEqualTo("No enabled tasks")
        job.cancel()
    }

    // --- Swipe-to-delete ----------------------------------------------------

    @Test
    fun swipeDelete_hidesTaskFromList() = runTest(mainDispatcher.dispatcher) {
        val vm = viewModel()
        val job = backgroundScope.launch { vm.uiState.collect {} }
        tasksFlow.value = listOf(task(id = 1), task(id = 2))
        advanceUntilIdle()

        vm.swipeDelete(task(id = 1))
        advanceUntilIdle()

        assertThat(vm.uiState.value.tasks.map { it.id }).containsExactly(2L)
        assertThat(vm.uiState.value.pendingDeleteTask?.id).isEqualTo(1L)
        job.cancel()
    }

    @Test
    fun undoSwipeDelete_restoresTaskToList() = runTest(mainDispatcher.dispatcher) {
        val vm = viewModel()
        val job = backgroundScope.launch { vm.uiState.collect {} }
        tasksFlow.value = listOf(task(id = 1), task(id = 2))
        advanceUntilIdle()

        vm.swipeDelete(task(id = 1))
        advanceUntilIdle()
        assertThat(vm.uiState.value.tasks.map { it.id }).containsExactly(2L)

        vm.undoSwipeDelete()
        advanceUntilIdle()

        assertThat(vm.uiState.value.tasks.map { it.id }).containsExactly(1L, 2L).inOrder()
        assertThat(vm.uiState.value.pendingDeleteTask).isNull()
        job.cancel()
    }

    @Test
    fun commitSwipeDelete_cancelsAndDeletesTask() = runTest(mainDispatcher.dispatcher) {
        val taskToDelete = task(id = 1)
        val vm = viewModel()
        vm.swipeDelete(taskToDelete)

        vm.commitSwipeDelete()
        advanceUntilIdle()

        coVerifyOrder {
            scheduler.cancel(1L)
            taskRepository.delete(taskToDelete)
        }
    }

    // --- unresolvedConflictCount / anyRunActive ----------------------------

    @Test
    fun unresolvedConflictCount_reflectsConflictRepositorySize() = runTest(mainDispatcher.dispatcher) {
        val vm = viewModel()
        val job = backgroundScope.launch { vm.uiState.collect {} }
        conflictsFlow.value = listOf(conflict(id = 1), conflict(id = 2), conflict(id = 3))
        advanceUntilIdle()

        assertThat(vm.uiState.value.unresolvedConflictCount).isEqualTo(3)
        job.cancel()
    }

    @Test
    fun unresolvedConflictCount_isZeroWhenNoConflicts() = runTest(mainDispatcher.dispatcher) {
        val vm = viewModel()
        val job = backgroundScope.launch { vm.uiState.collect {} }
        conflictsFlow.value = emptyList()
        advanceUntilIdle()

        assertThat(vm.uiState.value.unresolvedConflictCount).isEqualTo(0)
        job.cancel()
    }

    @Test
    fun anyRunActive_isTrueWhenARunIsRunning() = runTest(mainDispatcher.dispatcher) {
        val vm = viewModel()
        val job = backgroundScope.launch { vm.uiState.collect {} }
        tasksFlow.value = listOf(task(id = 1))
        runsFlow.value = listOf(run(id = 10, taskId = 1, status = SyncStatus.RUNNING))
        advanceUntilIdle()

        assertThat(vm.uiState.value.anyRunActive).isTrue()
        job.cancel()
    }

    @Test
    fun anyRunActive_isTrueWhenARunIsQueued() = runTest(mainDispatcher.dispatcher) {
        val vm = viewModel()
        val job = backgroundScope.launch { vm.uiState.collect {} }
        tasksFlow.value = listOf(task(id = 1))
        runsFlow.value = listOf(run(id = 10, taskId = 1, status = SyncStatus.QUEUED))
        advanceUntilIdle()

        assertThat(vm.uiState.value.anyRunActive).isTrue()
        job.cancel()
    }

    @Test
    fun anyRunActive_isFalseWhenLatestRunIsSuccess() = runTest(mainDispatcher.dispatcher) {
        val vm = viewModel()
        val job = backgroundScope.launch { vm.uiState.collect {} }
        tasksFlow.value = listOf(task(id = 1))
        runsFlow.value = listOf(run(id = 10, taskId = 1, status = SyncStatus.SUCCESS))
        advanceUntilIdle()

        assertThat(vm.uiState.value.anyRunActive).isFalse()
        job.cancel()
    }

    @Test
    fun anyRunActive_isFalseWhenNoRuns() = runTest(mainDispatcher.dispatcher) {
        val vm = viewModel()
        val job = backgroundScope.launch { vm.uiState.collect {} }
        runsFlow.value = emptyList()
        advanceUntilIdle()

        assertThat(vm.uiState.value.anyRunActive).isFalse()
        job.cancel()
    }

    // --- helpers ------------------------------------------------------------

    private fun task(
        id: Long,
        enabled: Boolean = true,
        name: String = "task-$id",
        remoteName: String = "gdrive",
        sourcePath: String = "/src",
        intervalMinutes: Int? = 60,
        scheduleDaysMask: Int = 0,
    ) = SyncTask(
        id = id,
        name = name,
        sourcePath = sourcePath,
        remoteName = remoteName,
        remotePath = "/dst",
        direction = SyncDirection.UPLOAD,
        intervalMinutes = intervalMinutes,
        scheduleDaysMask = scheduleDaysMask,
        enabled = enabled,
    )

    private fun run(
        id: Long,
        taskId: Long,
        status: SyncStatus = SyncStatus.SUCCESS,
        startedAt: Long = 1_000L,
        endedAt: Long? = null,
    ) = SyncRun(
        id = id,
        taskId = taskId,
        startedAtEpochMs = startedAt,
        endedAtEpochMs = endedAt,
        status = status,
    )

    private fun conflict(id: Long) = Conflict(
        id = id,
        taskId = 1,
        remoteName = "gdrive",
        basePath = "file.txt",
        variant1Path = "file.txt.conflict1",
        variant2Path = "file.txt.conflict2",
        variant1Size = 100,
        variant2Size = 200,
    )
}
