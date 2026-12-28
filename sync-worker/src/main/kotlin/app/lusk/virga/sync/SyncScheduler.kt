package app.lusk.virga.sync

import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import app.lusk.virga.core.data.SyncTaskRepository
import app.lusk.virga.core.common.model.SyncTask
import app.lusk.virga.core.datastore.PreferencesRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import android.content.Context
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first

/**
 * Schedules sync tasks with WorkManager. Periodic tasks honour the 15-minute
 * minimum interval; manual tasks are enqueued as one-shot work.
 *
 * Quiet-hours split: calendar one-shots are shifted past the blackout window HERE
 * (at schedule time). Periodic (WorkManager-managed) interval tasks are NOT shifted
 * here — the WORKER suppresses them at run time because WorkManager manages the
 * periodic cadence independently of when we enqueue.
 */

/**
 * WorkManager tag applied to every "sync all" WorkRequest. Public + top-level so
 * out-of-graph components (e.g. the Quick Settings [app.lusk.virga.widget.SyncTileService])
 * can query sync-all state against the single source of truth instead of duplicating
 * the literal — a silent drift if the two copies ever diverge.
 */
const val TAG_SYNC_ALL: String = "syncall"

@Singleton
class SyncScheduler @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val taskRepository: SyncTaskRepository,
    private val preferencesRepository: PreferencesRepository,
) {
    private val workManager get() = WorkManager.getInstance(context)

    /** Clock seam for tests that need to start a calendar run "at its due time". */
    internal var nowMs: () -> Long = { System.currentTimeMillis() }

    /** Enqueues an immediate one-time sync of [taskId] with per-task backoff if available. */
    fun syncNow(taskId: Long) {
        syncNow(taskId, backoffSeconds = DEFAULT_BACKOFF_SECONDS, backoffExponential = true)
    }

    /** Internal overload used by [syncAll] when the task is already loaded. */
    internal fun syncNow(
        taskId: Long,
        backoffSeconds: Long,
        backoffExponential: Boolean,
        tags: Set<String> = emptySet(),
    ) {
        val policy = if (backoffExponential) BackoffPolicy.EXPONENTIAL else BackoffPolicy.LINEAR
        val builder = OneTimeWorkRequestBuilder<SyncWorker>()
            .addTag(taskTag(taskId))
            .setInputData(workDataOf(SyncWorker.KEY_TASK_ID to taskId, SyncWorker.KEY_MANUAL to true))
            .setBackoffCriteria(policy, backoffSeconds, TimeUnit.SECONDS)
        tags.forEach { builder.addTag(it) }
        workManager.enqueueUniqueWork(
            uniqueName(taskId) + "_now",
            // KEEP, not REPLACE: a second "Sync now" (double-tap, or "sync all" while
            // one is running) must NOT cancel the in-flight transfer and record it as
            // failed. If a manual sync is already queued/running for this task, keep it.
            ExistingWorkPolicy.KEEP,
            builder.build(),
        )
    }

    /**
     * Enqueues an immediate one-time sync for every enabled task, optionally
     * filtered to a named [groupTag], sorted by (sortOrder ASC, id ASC).
     *
     * Each enqueued WorkRequest is tagged with [TAG_SYNC_ALL] and, when a
     * groupTag is provided, with "syncgroup:<groupTag>". Tags enable set-level
     * cancellation via [cancelSyncAll] and WorkManager queries by tag.
     *
     * Bounded concurrency note: no explicit N-worker semaphore is added here.
     * WorkManager's internal executor bounds parallelism, and Virga's rclone
     * engine shares a single daemon across concurrent runs via a refcount lease
     * (effective daemon parallelism is already coordinated). An explicit per-run
     * concurrency cap is intentionally deferred until a concrete need is
     * demonstrated; adding one here would require chaining workers or a
     * semaphore that could conflict with the per-task KEEP policy.
     *
     * Returns the number of tasks enqueued.
     */
    suspend fun syncAll(groupTag: String? = null): Int {
        val enabled = taskRepository.tasks.first().filter { it.enabled }
        val filtered = if (groupTag != null) enabled.filter { it.groupTag == groupTag } else enabled
        val sorted = filtered.sortedWith(compareBy({ it.sortOrder }, { it.id }))
        val tags = buildSet {
            add(TAG_SYNC_ALL)
            if (groupTag != null) add("$TAG_SYNC_GROUP_PREFIX$groupTag")
        }
        sorted.forEach { syncNow(it.id, it.backoffSeconds, it.backoffExponential, tags) }
        return sorted.size
    }

    /**
     * Cancels all work tagged with [TAG_SYNC_ALL] (when [groupTag] is null) or
     * the specific group tag "syncgroup:<groupTag>" (when non-null).
     *
     * Demonstrates the "addTag for set ops" deliverable from B10: a group of
     * tasks enqueued via [syncAll] can be cancelled atomically without knowing
     * each task's unique work name.
     */
    fun cancelSyncAll(groupTag: String? = null) {
        val tag = if (groupTag != null) "$TAG_SYNC_GROUP_PREFIX$groupTag" else TAG_SYNC_ALL
        workManager.cancelAllWorkByTag(tag)
    }

    /**
     * Enqueues an immediate one-time sync for every enabled task and returns how
     * many were enqueued. Delegates to [syncAll] with no group filter so all
     * callers continue to work without changes.
     */
    suspend fun syncAllEnabled(): Int = syncAll(groupTag = null)

    /**
     * (Re)registers the schedule for a task, or cancels it if manual/disabled.
     * A calendar schedule (specific weekdays + time) takes precedence over a
     * plain interval. Calendar runs are one-shots; [SyncWorker] arms the next one when
     * a run starts, since WorkManager periodic work can't target a time-of-day.
     */
    suspend fun schedule(task: SyncTask, afterMs: Long = 0L) {
        val interval = task.intervalMinutes
        when {
            !task.enabled -> cancel(task.id)
            task.scheduleDaysMask != 0 -> scheduleCalendar(task, afterMs)
            interval != null -> schedulePeriodic(task, interval, afterCancel = false)
            else -> dropSchedule(task.id)
        }
    }

    /**
     * A task that is still enabled but no longer scheduled loses its schedule, not its
     * runs: a sync in progress (or a manual one) is left to finish.
     */
    private fun dropSchedule(taskId: Long) {
        workManager.cancelStaleOccurrences(taskId, keepKey = null, keepRetrying = false)
        dropPeriodicUnlessRunning(taskId)
    }

    /**
     * Called by a scheduled run when it ends. If the task was edited to a calendar or to
     * manual-only while this run was in progress, WorkManager would re-enqueue the old
     * periodic work as soon as the run ends, so it is removed here.
     */
    suspend fun settleAfterRun(taskId: Long) {
        val task = taskRepository.getTask(taskId) ?: return
        val stillPeriodic = task.scheduleDaysMask == 0 && task.intervalMinutes != null
        if (!task.enabled || stillPeriodic) return // disabled tasks were already cancelled
        workManager.getWorkInfosForUniqueWork(uniqueName(taskId)).get()
            .filter { it.periodicityInfo != null && !it.state.isFinished }
            .forEach { workManager.cancelWorkById(it.id) }
    }

    /**
     * [afterCancel] is true when the previous periodic work was just cancelled to stop
     * a run. Newly registered periodic work runs at once unless it has an initial
     * delay, so that case waits one full interval instead of restarting immediately.
     */
    private fun schedulePeriodic(task: SyncTask, interval: Int, afterCancel: Boolean) {
        // A task switched from a calendar to an interval must not keep its old occurrence.
        workManager.cancelStaleOccurrences(task.id, keepKey = null, keepRetrying = false)
        val effectiveMinutes = interval.coerceAtLeast(MIN_INTERVAL_MINUTES)
        val policy = if (task.backoffExponential) BackoffPolicy.EXPONENTIAL else BackoffPolicy.LINEAR
        // UPDATE keeps the existing enqueue time, so a new request with no delay would be
        // due at once if the old one was still waiting out a delay. Carry that delay over:
        // re-registering must never bring a run forward.
        val startDelayMs = if (afterCancel) TimeUnit.MINUTES.toMillis(effectiveMinutes.toLong())
        else existingPeriodicDelayMs(task.id)
        val request = PeriodicWorkRequestBuilder<SyncWorker>(
            effectiveMinutes.toLong(), TimeUnit.MINUTES,
        )
            .addTag(taskTag(task.id))
            .setInitialDelay(startDelayMs, TimeUnit.MILLISECONDS)
            .setConstraints(task.toConstraints())
            .setInputData(workDataOf(SyncWorker.KEY_TASK_ID to task.id))
            .setBackoffCriteria(policy, task.backoffSeconds, TimeUnit.SECONDS)
            .build()
        workManager.enqueueUniquePeriodicWork(
            uniqueName(task.id),
            // The cancelled run's work is finished, so re-enqueue it outright; UPDATE
            // keeps the existing timing and is the right choice for plain re-registers.
            if (afterCancel) ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE else ExistingPeriodicWorkPolicy.UPDATE,
            request,
        )
    }

    private fun existingPeriodicDelayMs(taskId: Long): Long =
        workManager.getWorkInfosForUniqueWork(uniqueName(taskId)).get()
            .filter { it.periodicityInfo != null && !it.state.isFinished }
            .maxOfOrNull { it.initialDelayMillis } ?: 0L

    /**
     * Arms the next calendar occurrence as a one-shot with its own unique name (task id
     * plus due time and constraints) and enqueues it with KEEP, so calling this any
     * number of times (worker start, heartbeat, boot, edits) is harmless. Other
     * not-yet-started occurrences of the task are cancelled, so an edit moves the
     * schedule instead of adding to it, except one that is already due and still
     * matches the task's settings: that one is waiting for Wi-Fi, charging or storage. Nothing here touches a running sync, and
     * occurrences are never dependents of each other, so a failed run can't end the
     * schedule. The occurrence is shifted past the quiet-hours blackout if enabled.
     */
    private suspend fun scheduleCalendar(task: SyncTask, afterMs: Long = 0L) {
        val now = nowMs()
        val zone = ZoneId.systemDefault()
        // [afterMs] is the due time of the run that is arming this one. A run that wakes
        // slightly early must still queue an occurrence after its own, not its own again.
        val rawNextMs = computeNextCalendarMs(task, maxOf(now, afterMs), zone)
        if (rawNextMs <= now) return
        val nextMs = applyQuietHours(rawNextMs, zone)
        val calPolicy = if (task.backoffExponential) BackoffPolicy.EXPONENTIAL else BackoffPolicy.LINEAR
        val constraints = task.toConstraints()
        // The key includes the settings baked into the request, so editing them (not
        // just the time) replaces the queued occurrence rather than keeping a stale one.
        val signature = task.calendarSignature(calPolicy)
        val key = "$nextMs-$signature"
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setInitialDelay(nextMs - now, TimeUnit.MILLISECONDS)
            .setConstraints(constraints)
            .addTag(taskTag(task.id))
            .addTag(calendarTag(task.id))
            .addTag(occurrenceTag(key))
            .setInputData(workDataOf(SyncWorker.KEY_TASK_ID to task.id, SyncWorker.KEY_DUE_MS to nextMs))
            .setBackoffCriteria(calPolicy, task.backoffSeconds, TimeUnit.SECONDS)
            .build()
        workManager.enqueueUniqueWork(occurrenceName(task.id, key), ExistingWorkPolicy.KEEP, request)
        // An occurrence that is already due and still matches the task is only waiting for
        // its constraints; it must survive re-arming (app start, boot, heartbeat, cancel).
        workManager.cancelStaleOccurrences(
            task.id, keepKey = key, keepDueSignature = signature, nowMs = now,
        )
        // A task switched from an interval to a calendar must not keep its periodic work.
        // Skipped while that work is running so rescheduling never interrupts a sync.
        dropPeriodicUnlessRunning(task.id)
    }

    private fun dropPeriodicUnlessRunning(taskId: Long) {
        val infos = workManager.getWorkInfosForUniqueWork(uniqueName(taskId)).get()
        val periodic = infos.filter { it.periodicityInfo != null && !it.state.isFinished }
        if (periodic.none { it.state == androidx.work.WorkInfo.State.RUNNING }) {
            periodic.forEach { workManager.cancelWorkById(it.id) }
        }
    }

    private fun computeNextCalendarMs(task: SyncTask, now: Long, zone: ZoneId): Long =
        if (task.scheduleTimes.isNotEmpty()) {
            SyncSchedule.nextOccurrenceMs(task.scheduleDaysMask, task.scheduleTimes, now, zone)
        } else {
            SyncSchedule.nextOccurrenceMs(
                task.scheduleDaysMask, task.scheduleHour, task.scheduleMinute, now, zone,
            )
        }

    /**
     * Suspends to read quiet-hours prefs off the caller's coroutine (callers invoke
     * [schedule] from a coroutine, never blocking the main thread). Returns the
     * shifted candidate, or the original if quiet hours are disabled or prefs fail.
     */
    private suspend fun applyQuietHours(candidateMs: Long, zone: ZoneId): Long {
        val prefs = runCatching { preferencesRepository.preferences.first() }
            .getOrNull() ?: return candidateMs
        if (!prefs.quietHoursEnabled) return candidateMs
        return SyncSchedule.shiftPastBlackout(
            candidateMs, prefs.quietHoursStartMinutes, prefs.quietHoursEndMinutes, zone,
        )
    }

    /**
     * Removes every trace of [taskId]'s work: its schedule (periodic and calendar
     * occurrences), any queued or running manual sync. Used when a task is disabled or
     * deleted. To stop a run but keep the schedule, use [cancelRun].
     */
    fun cancel(taskId: Long) {
        workManager.cancelUniqueWork(uniqueName(taskId))
        workManager.cancelUniqueWork(uniqueName(taskId) + "_now")
        workManager.cancelAllWorkByTag(taskTag(taskId))
    }

    /**
     * Stops the run of [taskId] that is in progress, scheduled or manual, and keeps
     * its schedule. A calendar's next occurrence is its own work and is untouched.
     * Cancelling a periodic run ends that periodic work, so it is registered again
     * with a full-interval delay; otherwise it would restart straight away.
     */
    suspend fun cancelRun(taskId: Long) {
        workManager.cancelUniqueWork(uniqueName(taskId) + "_now")
        val running = workManager.runningWorkFor(taskId)
        running.forEach { workManager.cancelWorkById(it.id) }
        val task = taskRepository.getTask(taskId)?.takeIf { it.enabled } ?: return
        val interval = task.intervalMinutes
        when {
            task.scheduleDaysMask != 0 -> scheduleCalendar(task)
            interval != null && running.any { it.periodicityInfo != null } ->
                schedulePeriodic(task, interval, afterCancel = true)
        }
    }

    /** Stops every run in progress, scheduled or manual, and keeps all schedules. */
    suspend fun cancelAllRuns() {
        taskRepository.tasks.first().forEach { cancelRun(it.id) }
    }

    /**
     * Brings every scheduled task's work back to the state its settings describe: used
     * after reboot, on app start and by the watchdog heartbeat. Missing schedules are
     * restored, calendar work left by the old scheme is removed, and the rest is a
     * no-op (KEEP / UPDATE). Safe while a sync runs: it never stops one.
     */
    suspend fun rescheduleAll() {
        taskRepository.scheduledTasks().forEach { task ->
            workManager.purgeLegacyCalendarWork(task.id, calendarTask = task.scheduleDaysMask != 0)
            schedule(task)
        }
    }

    /** Everything baked into a calendar request, so an edit to any of it changes the key. */
    private fun SyncTask.calendarSignature(policy: BackoffPolicy): String =
        "$wifiOnly-$requiresCharging-${policy.ordinal}-$backoffSeconds-$scheduleDaysMask-" +
            "${scheduleTimes.hashCode()}-$scheduleHour-$scheduleMinute"

    private fun SyncTask.toConstraints(): Constraints = Constraints.Builder()
        .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
        .setRequiresCharging(requiresCharging)
        .setRequiresStorageNotLow(true)
        .build()

    private fun uniqueName(taskId: Long): String = SyncWorker.UNIQUE_PREFIX + taskId

    private companion object {
        const val MIN_INTERVAL_MINUTES = 15
        /** Fallback backoff for syncNow(taskId) callers that don't have a task object. */
        const val DEFAULT_BACKOFF_SECONDS = 30L
        /** Prefix for per-group tags: "syncgroup:<groupTag>". */
        const val TAG_SYNC_GROUP_PREFIX = "syncgroup:"
    }
}
