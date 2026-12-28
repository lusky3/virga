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
internal fun taskTag(taskId: Long): String = "$TASK_TAG_PREFIX$taskId"

internal const val TASK_TAG_PREFIX: String = "task:"

/** Tag on every calendar occurrence of [taskId]. */
internal fun calendarTag(taskId: Long): String = "cal:$taskId"

/** Tag identifying one occurrence by its [occurrenceKey] (due time and constraints). */
internal fun occurrenceTag(occurrenceKey: String): String = "due:$occurrenceKey"

/** Unique name of one calendar occurrence. Distinct names mean no occurrence is ever
 *  a WorkManager dependent of another, so one run's result can't fail the next. */
internal fun occurrenceName(taskId: Long, occurrenceKey: String): String =
    SyncWorker.UNIQUE_PREFIX + taskId + "_at_" + occurrenceKey

/**
 * Every WorkInfo of [taskId] that is RUNNING right now, whatever its unique name. Runs
 * started by the old version carry no task tag, so the bare unique name is read too.
 */
internal fun WorkManager.runningWorkFor(taskId: Long): List<WorkInfo> {
    val tagged = runCatching { getWorkInfosByTag(taskTag(taskId)).get() }.getOrDefault(emptyList())
    val legacy = runCatching { getWorkInfosForUniqueWork(SyncWorker.UNIQUE_PREFIX + taskId).get() }
        .getOrDefault(emptyList())
    return (tagged + legacy).distinctBy { it.id }.filter { it.state == WorkInfo.State.RUNNING }
}

/** Due time (epoch ms) encoded in an occurrence key; a key without one is never "already due". */
internal fun occurrenceDueMs(occurrenceKey: String): Long =
    occurrenceKey.substringBefore('-').toLongOrNull() ?: Long.MAX_VALUE

/** Settings signature encoded in an occurrence key (everything after the due time). */
internal fun occurrenceSignature(occurrenceKey: String): String = occurrenceKey.substringAfter('-', "")

/**
 * Cancels the not-yet-started calendar occurrences of [taskId], except the one
 * carrying [keepKey]. A RUNNING one is never touched. A run waiting to retry (ENQUEUED
 * with attempts already made) is left alone when [keepRetrying] is true, so re-arming
 * never drops it.
 *
 * An occurrence that is already due at [nowMs] and carries [keepDueSignature] is kept
 * too: it is only waiting for Wi-Fi, charging or storage, and re-arming must not turn
 * it into a skipped backup. An edit changes the signature, so it still replaces it.
 */
internal fun WorkManager.cancelStaleOccurrences(
    taskId: Long,
    keepKey: String?,
    keepDueSignature: String = "",
    nowMs: Long = 0L,
    keepRetrying: Boolean = true,
) {
    val keep = keepKey?.let(::occurrenceTag)
    val candidates = getWorkInfosByTag(calendarTag(taskId)).get()
        .filter { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED }
        .filter { !keepRetrying || it.runAttemptCount == 0 }
        .filter { keep == null || keep !in it.tags }
    // Of several overdue occurrences (a phone offline for days) only the latest is kept:
    // one catch-up backup covers them all, and the rest would just run back to back.
    val waiting = candidates.filter { it.isDueWaitingWith(keepDueSignature, nowMs) }
    val latest = waiting.maxByOrNull { it.dueMs() }
    candidates.filter { it != latest }.forEach { cancelWorkById(it.id) }
}

private fun WorkInfo.dueMs(): Long =
    occurrenceDueMs(tags.firstOrNull { it.startsWith(OCCURRENCE_PREFIX) }.orEmpty().removePrefix(OCCURRENCE_PREFIX))

/** True if this is an occurrence already due at [nowMs] whose settings signature is [signature]. */
private fun WorkInfo.isDueWaitingWith(signature: String, nowMs: Long): Boolean {
    val key = tags.firstOrNull { it.startsWith(OCCURRENCE_PREFIX) }.orEmpty().removePrefix(OCCURRENCE_PREFIX)
    return occurrenceDueMs(key) <= nowMs && occurrenceSignature(key) == signature
}

private const val OCCURRENCE_PREFIX = "due:"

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
