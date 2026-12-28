package app.lusk.virga.widget

import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.LaunchedEffect
import app.lusk.virga.R
import app.lusk.virga.core.designsystem.theme.VirgaTheme
import app.lusk.virga.lock.AppLockGate
import app.lusk.virga.sync.SyncOrigin
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Trampoline activity for the "Sync all" launcher shortcut (D7b).
 *
 * With App Lock off it enqueues a sync of all enabled tasks via WorkManager,
 * shows a brief Toast, and finishes immediately (transparent theme, no visible
 * UI). With App Lock on it first shows the lock screen and only enqueues after
 * the user unlocks. WorkManager owns the durable work once enqueued, so this
 * activity can finish before the coroutine completes.
 *
 * SEC: exported=true is required because a launcher shortcut must be able to
 * start this activity from outside the app. It exposes no privileged Virga
 * internals; it only enqueues work that the user explicitly triggered via the
 * shortcut, and it requires unlock when App Lock is on. excludeFromRecents keeps
 * it out of the task switcher.
 */
@AndroidEntryPoint
class SyncAllShortcutActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            VirgaTheme {
                AppLockGate(activity = this) {
                    LaunchedEffect(Unit) {
                        enqueueSyncAll()
                        finish()
                    }
                }
            }
        }
    }

    private fun enqueueSyncAll() {
        Toast.makeText(this, getString(R.string.shortcut_sync_all_toast), Toast.LENGTH_SHORT).show()
        val appContext = applicationContext
        // Detached scope: this activity finishes before the coroutine completes.
        // WorkManager owns durable delivery once syncAllEnabled() enqueues the work.
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            val entryPoint = EntryPointAccessors.fromApplication(
                appContext,
                VirgaWidgetEntryPoint::class.java,
            )
            runCatching { entryPoint.syncScheduler().syncAllEnabled(SyncOrigin.REQUESTED) }
                .onFailure { Log.w(TAG, "Shortcut sync-all enqueue failed", it) }
        }
    }

    private companion object {
        const val TAG = "SyncAllShortcut"
    }
}
