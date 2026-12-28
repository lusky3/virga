package app.lusk.virga.sync

import android.content.Context
import androidx.work.WorkInfo
import androidx.work.WorkManager
import app.lusk.virga.core.common.model.SyncProgress
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Reads live [SyncProgress] for a task off WorkManager (WS1.1). A task's work lives
 * under several unique names (periodic, one per calendar occurrence, manual), so it
 * is observed by task tag and the RUNNING one wins. Emits null whenever nothing is running for the task.
 *
 * This is the clean, process-death-surviving mechanism (the alternative — an
 * in-memory bus — is lost when the worker's process dies).
 */
@Singleton
class SyncProgressMonitor @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val workManager = WorkManager.getInstance(context)

    fun progressFor(taskId: Long): Flow<SyncProgress?> {
        return workManager.getWorkInfosByTagFlow(taskTag(taskId))
            .map { infos ->
                infos.firstOrNull { it.state == WorkInfo.State.RUNNING }
                    ?.let { SyncProgressData.decode(it.progress) }
            }
            .distinctUntilChanged()
    }

    /**
     * Ids of tasks that have a one-off sync queued but not started: it is waiting for the
     * task's Wi-Fi, charging or storage setting (or for quiet hours to end).
     */
    fun waitingTaskIds(): Flow<Set<Long>> =
        workManager.getWorkInfosByTagFlow(TAG_MANUAL_RUN)
            .map { infos -> waitingTaskIdsOf(infos) }
            .distinctUntilChanged()
}

/** Task ids of the [infos] that are queued and have not started. */
internal fun waitingTaskIdsOf(infos: List<WorkInfo>): Set<Long> =
    infos.filter { it.state == WorkInfo.State.ENQUEUED }
        .flatMap { info -> info.tags.mapNotNull { tag -> taskIdOfTag(tag) } }
        .toSet()

private fun taskIdOfTag(tag: String): Long? =
    if (tag.startsWith(TASK_TAG_PREFIX)) tag.removePrefix(TASK_TAG_PREFIX).toLongOrNull() else null
