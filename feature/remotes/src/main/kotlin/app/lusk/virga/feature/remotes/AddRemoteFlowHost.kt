package app.lusk.virga.feature.remotes

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import app.lusk.virga.core.common.model.RemoteOption
import app.lusk.virga.core.common.model.RemoteProvider
import app.lusk.virga.core.designsystem.theme.VirgaSpacing
import app.lusk.virga.feature.remotes.oauth.launchCustomTab

/**
 * True when the modal "Completing sign-in…" progress dialog should cover the
 * screen. Suppressed while daemon OAuth is showing an interactive paste-token
 * or required-field prompt inside the sheet so the user can fill it in.
 */
internal fun shouldShowOAuthProgressDialog(state: RemotesUiState): Boolean =
    state.oauthInProgress &&
        state.daemonOAuthTokenPrompt == null &&
        state.daemonOAuthFieldPrompt == null

/**
 * Shared modal shown while sign-in is in progress. Gives the user a Cancel
 * escape hatch if they dismiss the Custom Tab without completing OAuth.
 */
@Composable
internal fun OAuthInProgressDialog(onCancel: () -> Unit) {
    val oauthProgressCd = stringResource(R.string.remotes_cd_oauth_progress)
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(stringResource(R.string.remotes_oauth_in_progress)) },
        text = {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { contentDescription = oauthProgressCd },
            )
        },
        confirmButton = {
            TextButton(onClick = onCancel) {
                Text(stringResource(R.string.remotes_oauth_cancel))
            }
        },
    )
}

/**
 * Launches the Custom Tab whenever [launchUrl] emits, without closing the Add
 * Remote sheet so daemon OAuth prompts and error messages stay visible on return.
 */
@Composable
internal fun ObserveOAuthLaunchUrl(
    launchUrl: String?,
    onConsumed: () -> Unit,
) {
    val context = LocalContext.current
    LaunchedEffect(launchUrl) {
        launchUrl?.let { url ->
            launchCustomTab(context, url)
            onConsumed()
        }
    }
}

/**
 * Displays ViewModel snackbar messages in [snackbar], clearing [message] before
 * showing so navigation away cannot replay a stale message on return.
 */
@Composable
internal fun ObserveRemotesMessage(
    message: String?,
    snackbar: SnackbarHostState,
    onClear: () -> Unit,
) {
    LaunchedEffect(message) {
        message?.let { msg ->
            onClear()
            snackbar.showSnackbar(msg)
        }
    }
}

/**
 * Renders [snackbar] above in-window bottom sheets so OAuth/form errors are
 * never hidden behind the sheet scrim.
 */
@Composable
internal fun OverlaySnackbarHost(snackbar: SnackbarHostState) {
    Box(Modifier.fillMaxSize()) {
        SnackbarHost(
            hostState = snackbar,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .imePadding(),
        )
    }
}

/**
 * Wires [AddRemoteDialog] in add mode to [viewModel]. Shared by [RemotesScreen]
 * and [AddRemoteScreen] so both destinations always support the same prompts,
 * errors, cancel paths, and ViewModel-backed draft state.
 */
@Composable
internal fun BoundAddRemoteDialog(
    viewModel: RemotesViewModel,
    state: RemotesUiState,
    providersLoaded: List<RemoteProvider>?,
    onDismiss: () -> Unit,
) {
    AddRemoteDialog(
        state = AddRemoteDialogState(
            oauthProviders = viewModel.oauthProviders,
            error = state.addDraft.error,
            customClientIds = state.customClientIds,
            providersLoaded = providersLoaded,
            pickerEntries = viewModel.pickerEntries(),
            existingRemotes = state.remotes,
            oauthInProgress = state.oauthInProgress,
            daemonOAuthTokenPrompt = state.daemonOAuthTokenPrompt,
            daemonOAuthFieldPrompt = state.daemonOAuthFieldPrompt,
            draft = state.addDraft,
        ),
        callbacks = buildAddCallbacks(viewModel, onDismiss),
    )
}

private fun buildAddCallbacks(
    viewModel: RemotesViewModel,
    onDismiss: () -> Unit,
): AddRemoteDialogCallbacks = AddRemoteDialogCallbacks(
    onEnsureProviders = viewModel::ensureProvidersLoaded,
    allOptionsForBackend = viewModel::allOptionsForBackend,
    setupKindFor = viewModel::setupKindFor,
    onDismiss = onDismiss,
    onManualConfirm = { name, type, params ->
        viewModel.updateAddDraft { it.copy(error = null) }
        viewModel.addRemote(name, type, params) { success, error ->
            if (!success) viewModel.updateAddDraft { it.copy(error = error) }
        }
    },
    onCryptConfirm = { name, baseRemote, basePath, password, salt ->
        viewModel.updateAddDraft { it.copy(error = null) }
        viewModel.createCrypt(name, baseRemote, basePath, password, salt) { success, error ->
            if (!success) viewModel.updateAddDraft { it.copy(error = error) }
        }
    },
    onWrapperConfirm = { name, type, params ->
        viewModel.updateAddDraft { it.copy(error = null) }
        viewModel.addRemote(name, type, params) { success, error ->
            if (!success) viewModel.updateAddDraft { it.copy(error = error) }
        }
    },
    onOAuth = { provider, name -> viewModel.startOAuth(provider, name) },
    onDaemonOAuth = { type, name, clientId, clientSecret ->
        viewModel.startDaemonOAuth(type, name, clientId, clientSecret)
    },
    onDaemonOAuthDesktop = { type, name, clientId, clientSecret ->
        viewModel.startDaemonOAuth(type, name, clientId, clientSecret, forcePasteToken = true)
    },
    onSubmitDaemonOAuthToken = viewModel::submitDaemonOAuthToken,
    onSubmitDaemonOAuthFieldAnswer = viewModel::submitDaemonOAuthFieldAnswer,
    onCancelDaemonOAuth = viewModel::cancelDaemonOAuth,
    onSaveClientId = viewModel::saveClientId,
    onClearClientId = viewModel::clearClientId,
    onSaveClientSecret = viewModel::saveClientSecret,
    onClearClientSecret = viewModel::clearClientSecret,
    onUpdateDraft = viewModel::updateAddDraft,
)

/**
 * Wires [AddRemoteDialog] in edit mode to [viewModel], keeping edited values
 * (including sensitive fields) in ViewModel memory across rotation.
 */
@Composable
internal fun BoundEditRemoteDialog(
    viewModel: RemotesViewModel,
    state: RemotesUiState,
    editMode: EditModeState,
    providersLoaded: List<RemoteProvider>?,
) {
    AddRemoteDialog(
        state = AddRemoteDialogState(
            editMode = editMode,
            oauthProviders = emptyList(),
            error = state.editDraft.error,
            customClientIds = state.customClientIds,
            providersLoaded = providersLoaded,
            existingRemotes = state.remotes,
            editDraft = state.editDraft,
        ),
        callbacks = AddRemoteDialogCallbacks(
            onEnsureProviders = viewModel::ensureProvidersLoaded,
            allOptionsForBackend = viewModel::allOptionsForBackend,
            onDismiss = viewModel::dismissEditRemote,
            onEditConfirm = { values ->
                viewModel.updateEditDraft { it.copy(error = null) }
                viewModel.submitEdit(editMode.remoteName, values) { success, error ->
                    if (!success) viewModel.updateEditDraft { it.copy(error = error) }
                }
            },
            onManualConfirm = { _, _, _ -> },
            onOAuth = { _, _ -> },
            onSaveClientId = { _, _ -> },
            onClearClientId = {},
            onUpdateEditDraft = viewModel::updateEditDraft,
        ),
    )
}

@Composable
internal fun EditRemoteContent(
    editMode: EditModeState,
    state: AddRemoteDialogState,
    callbacks: AddRemoteDialogCallbacks,
) {
    val editSchemaOptions = remember(editMode, state.providersLoaded) {
        callbacks.allOptionsForBackend(editMode.remoteType)
    }
    val sensitiveKeys = remember(editMode, editSchemaOptions) {
        editMode.passwordKeys + editSchemaOptions?.let(::sensitiveOptionKeys).orEmpty()
    }
    val updateEdit = callbacks.onUpdateEditDraft ?: {}
    LaunchedEffect(editMode.remoteName, editSchemaOptions) {
        if (editSchemaOptions != null && state.editDraft.seededForRemote != editMode.remoteName) {
            val initial = editMode.loadedParams
                .filterKeys { k -> k != "type" && k !in sensitiveKeys }
            updateEdit { it.copy(values = initial, seededForRemote = editMode.remoteName) }
        }
    }
    val editValues = remember(state.editDraft.values) {
        DraftMutableMap(state.editDraft.values) { updated ->
            updateEdit { it.copy(values = updated) }
        }
    }
    EditRemoteFormColumn(
        editMode = editMode,
        editSchemaOptions = editSchemaOptions,
        editValues = editValues,
        state = state,
        callbacks = callbacks,
    )
}

@Composable
private fun EditRemoteFormColumn(
    editMode: EditModeState,
    editSchemaOptions: List<RemoteOption>?,
    editValues: MutableMap<String, String>,
    state: AddRemoteDialogState,
    callbacks: AddRemoteDialogCallbacks,
) {
    val updateEdit = callbacks.onUpdateEditDraft ?: {}
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = VirgaSpacing.lg, vertical = VirgaSpacing.sm)
            .padding(bottom = VirgaSpacing.lg),
        verticalArrangement = Arrangement.spacedBy(VirgaSpacing.sm),
    ) {
        Text(
            stringResource(R.string.remotes_edit_dialog_title),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(bottom = VirgaSpacing.sm),
        )
        OutlinedTextField(
            value = editMode.remoteName,
            onValueChange = {},
            label = { Text(stringResource(R.string.remotes_edit_field_name_readonly)) },
            enabled = false,
            modifier = Modifier.fillMaxWidth(),
        )
        if (editSchemaOptions != null) {
            TypedOptionFields(
                options = editSchemaOptions,
                values = editValues,
                showAdvanced = state.editDraft.showAdvanced,
                onToggleAdvanced = { updateEdit { it.copy(showAdvanced = !it.showAdvanced) } },
                backendType = editMode.remoteType.ifEmpty { null },
            )
            if (editSchemaOptions.any { it.isPassword || it.sensitive }) {
                Text(
                    stringResource(R.string.remotes_edit_password_keep_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        EditRemoteFooter(state = state, callbacks = callbacks)
    }
}

@Composable
private fun EditRemoteFooter(
    state: AddRemoteDialogState,
    callbacks: AddRemoteDialogCallbacks,
) {
    if (state.error != null) {
        Text(
            state.error,
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall,
        )
    }
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        TextButton(onClick = callbacks.onDismiss) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, null)
            Text(stringResource(R.string.remotes_back))
        }
        TextButton(onClick = { callbacks.onEditConfirm(state.editDraft.values) }) {
            Text(stringResource(R.string.remotes_edit_save))
        }
    }
}
