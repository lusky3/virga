package app.lusk.virga.sync

import androidx.work.WorkInfo
import androidx.work.WorkManager

/**
 * Helpers that find and tidy a task's WorkManager work by TAG rather than by unique
 * name. A task can have work under several unique names (the periodic one, one name
 * per calendar occurrence, and the manual "_now" one), so tags are the one handle
 * that reaches all of it.
 */

/** Tag on every request (periodic, calendar occurrence, manual) of [taskId]. */
internal fun taskTag(taskId: Long): String = "task:$taskId"

/** Tag on every calendar occurrence of [taskId]. */
internal fun calendarTag(taskId: Long): String = "cal:$taskId"

/** Tag identifying one occurrence by its [occurrenceKey] (due time and constraints). */
internal fun occurrenceTag(occurrenceKey: String): String = "due:$occurrenceKey"

/** Unique name of one calendar occurrence. Distinct names mean no occurrence is ever
 *  a WorkManager dependent of another, so one run's result can't fail the next. */
internal fun occurrenceName(taskId: Long, occurrenceKey: String): String =
    SyncWorker.UNIQUE_PREFIX + taskId + "_at_" + occurrenceKey

/** Every WorkInfo of [taskId] that is RUNNING right now, whatever its unique name. */
internal fun WorkManager.runningWorkFor(taskId: Long): List<WorkInfo> =
    runCatching { getWorkInfosByTag(taskTag(taskId)).get() }
        .getOrDefault(emptyList())
        .filter { it.state == WorkInfo.State.RUNNING }

/**
 * Cancels the not-yet-started calendar occurrences of [taskId], except the one
 * carrying [keepKey]. A run waiting to retry (ENQUEUED with attempts already made)
 * is left alone so re-arming never drops it; a RUNNING one is never touched.
 */
internal fun WorkManager.cancelStaleOccurrences(taskId: Long, keepKey: String?) {
    val keep = keepKey?.let(::occurrenceTag)
    getWorkInfosByTag(calendarTag(taskId)).get()
        .filter { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED }
        .filter { it.runAttemptCount == 0 && (keep == null || keep !in it.tags) }
        .forEach { cancelWorkById(it.id) }
}

/**
 * Removes calendar work queued by the old scheme under the bare `sync_task_<id>`
 * name (a chain of one-shots where each was a dependent of the previous). Anything
 * not RUNNING is cancelled, which also drops blocked dependents; a run in progress
 * is left to finish. Periodic work under that name is the interval schedule, so it
 * is only touched when [calendarTask] says the task is now a calendar task.
 */
internal fun WorkManager.purgeLegacyCalendarWork(taskId: Long, calendarTask: Boolean) {
    if (!calendarTask) return
    getWorkInfosForUniqueWork(SyncWorker.UNIQUE_PREFIX + taskId).get()
        .filter { it.state != WorkInfo.State.RUNNING && !it.state.isFinished }
        .forEach { cancelWorkById(it.id) }
}
