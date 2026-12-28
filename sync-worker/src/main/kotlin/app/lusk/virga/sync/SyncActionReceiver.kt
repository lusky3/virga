package app.lusk.virga.sync

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationManagerCompat
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Handles notification actions (Cancel / Retry) for in-progress and failed syncs.
 *
 * Triggered only by explicit PendingIntents built in [SyncNotifications]; the
 * receiver is not exported and carries no intent-filter, so it is unreachable
 * from outside the app.
 */
@AndroidEntryPoint
class SyncActionReceiver : BroadcastReceiver() {

    @Inject lateinit var scheduler: SyncScheduler

    override fun onReceive(context: Context, intent: Intent) {
        val taskId = intent.getLongExtra(EXTRA_TASK_ID, -1L)
        if (taskId <= 0L) return

        when (intent.action) {
            ACTION_CANCEL -> {
                // Stop the run but keep the schedule; the receiver may be gone before
                // the suspend call finishes, so hold it open with goAsync.
                val pending = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        scheduler.cancelRun(taskId)
                    } finally {
                        pending.finish()
                    }
                }
            }
            ACTION_RETRY  -> retry(taskId)
            else          -> return
        }

        // Dismiss this task's result (error) notification after acting on it.
        // Result ids are now per-task (sync-M4), so target this task's id.
        NotificationManagerCompat.from(context).cancel(SyncNotifications.resultId(taskId))
    }

    /** Retry is a request from the user: it follows the task's settings and waits if they aren't met. */
    private fun retry(taskId: Long) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                scheduler.syncNow(taskId, SyncOrigin.REQUESTED)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_CANCEL  = "app.lusk.virga.action.CANCEL_SYNC"
        const val ACTION_RETRY   = "app.lusk.virga.action.RETRY_SYNC"
        const val EXTRA_TASK_ID  = "task_id"
    }
}
