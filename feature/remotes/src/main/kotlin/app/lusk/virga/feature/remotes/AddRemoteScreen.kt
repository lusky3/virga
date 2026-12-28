package app.lusk.virga.feature.remotes

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/**
 * Standalone "add a cloud account" destination — the same [BoundAddRemoteDialog]
 * the Remotes tab uses, pushed onto the caller's own back stack (first-sync
 * wizard, task editor) so adding an account returns directly there.
 *
 * [onDone] is invoked once when an account is genuinely added (signalled via
 * [RemotesUiState.addedRemoteName] — never inferred from the remotes list
 * loading late) or when the user dismisses the sheet.
 */
@Composable
fun AddRemoteScreen(
    onDone: () -> Unit,
    viewModel: RemotesViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val launchUrl by viewModel.launchUrl.collectAsStateWithLifecycle()
    val providersLoaded by viewModel.providers.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }

    var finished by remember { mutableStateOf(false) }
    fun finishOnce() {
        if (!finished) {
            finished = true
            onDone()
        }
    }

    LaunchedEffect(state.addedRemoteName) {
        if (state.addedRemoteName != null) {
            viewModel.consumeAddedRemote()
            finishOnce()
        }
    }
    ObserveOAuthLaunchUrl(launchUrl = launchUrl, onConsumed = viewModel::onLaunchUrlConsumed)
    ObserveRemotesMessage(
        message = state.message,
        snackbar = snackbar,
        onClear = viewModel::clearMessage,
    )

    if (shouldShowOAuthProgressDialog(state)) {
        OAuthInProgressDialog(onCancel = viewModel::cancelOAuth)
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(Modifier.fillMaxSize()) {
            BoundAddRemoteDialog(
                viewModel = viewModel,
                state = state,
                providersLoaded = providersLoaded,
                onDismiss = {
                    viewModel.dismissAddSheet()
                    finishOnce()
                },
            )
            OverlaySnackbarHost(snackbar = snackbar)
        }
    }
}
