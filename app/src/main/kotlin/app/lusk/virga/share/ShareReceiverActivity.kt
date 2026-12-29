package app.lusk.virga.share

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.core.content.IntentCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.lusk.virga.core.designsystem.theme.VirgaTheme
import app.lusk.virga.lock.AppLockGate
import dagger.hilt.android.AndroidEntryPoint

/**
 * Handles ACTION_SEND and ACTION_SEND_MULTIPLE share intents. Displays a small
 * Compose UI for the user to pick a destination remote and upload shared file(s).
 * Independent from [app.lusk.virga.MainActivity] — does not touch the nav graph.
 */
@AndroidEntryPoint
class ShareReceiverActivity : AppCompatActivity() {

    private val viewModel: ShareReceiverViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        // Seed URIs before setContent so name resolution is dispatched to IO
        // exactly once and never runs as a composition side effect. An empty
        // share (plain text, say) is shown as an explanation, not closed silently.
        if (!viewModel.isSeeded) viewModel.setUris(extractUris(intent))

        setContent {
            VirgaTheme {
                AppLockGate(activity = this) {
                    val state by viewModel.uiState.collectAsStateWithLifecycle()
                    ShareReceiverScreen(
                        state = state,
                        callbacks = ShareReceiverCallbacks(
                            onRemoteSelected = viewModel::selectRemote,
                            onDestPathChanged = viewModel::setDestPath,
                            onUpload = viewModel::upload,
                            onDismiss = ::finish,
                        ),
                    )
                }
            }
        }
    }

    /**
     * Reads the shared streams. Another app controls the extras, so a null item, a
     * wrong type or an unreadable bundle must never throw: they all become an empty
     * (or shorter) share, which the screen explains.
     */
    private fun extractUris(intent: Intent?): List<Uri> {
        if (intent == null) return emptyList()
        return try {
            when (intent.action) {
                Intent.ACTION_SEND ->
                    listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
                Intent.ACTION_SEND_MULTIPLE ->
                    IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                        .orEmpty()
                        .filterIsInstance<Uri>()
                else -> emptyList()
            }
        } catch (_: RuntimeException) {
            emptyList()
        }
    }
}
