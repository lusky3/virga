package app.lusk.virga.feature.remotes

import android.content.res.Configuration
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.lusk.virga.core.common.model.Remote
import app.lusk.virga.core.designsystem.component.hiddenBehindSheet
import app.lusk.virga.core.designsystem.component.EmptyState
import app.lusk.virga.core.designsystem.theme.VirgaSpacing

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RemotesScreen(
    onOpenBrowser: (remoteName: String?) -> Unit,
    onCreateTask: (String) -> Unit = {},
    /** Account to sign in again as soon as the list is ready (set by the file browser). */
    autoReauthRemote: String? = null,
    viewModel: RemotesViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val launchUrl by viewModel.launchUrl.collectAsStateWithLifecycle()
    val providersLoaded by viewModel.providers.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var remoteToDelete by remember { mutableStateOf<Remote?>(null) }
    var remoteToDedupe by remember { mutableStateOf<Remote?>(null) }
    var showExportDialog by remember { mutableStateOf(false) }
    // Passphrase stashed between the export-dialog confirm and the launcher callback.
    // Null → raw export; non-null → encrypted. Zeroed in the launcher callback.
    var stagedExportPassphrase by remember { mutableStateOf<CharArray?>(null) }
    var stagedExportRedacted by remember { mutableStateOf(false) }
    var uriToImport by remember { mutableStateOf<Uri?>(null) }
    // Name and redacted flag staged between single-export dialog confirm and launcher callback.
    var stagedSingleExportRemote by remember { mutableStateOf<String?>(null) }
    var stagedSingleExportRedacted by remember { mutableStateOf(false) }

    val listState = rememberLazyListState()
    val fabExpanded by remember { derivedStateOf { !listState.canScrollBackward } }

    // One tap from the file browser: start signing in once the account shows up in the list.
    var autoReauthStarted by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(autoReauthRemote, state.remotes) {
        if (autoReauthRemote != null && !autoReauthStarted && state.remotes.any { it.name == autoReauthRemote }) {
            autoReauthStarted = true
            viewModel.reauthRemote(autoReauthRemote)
        }
    }

    ObserveOAuthLaunchUrl(launchUrl = launchUrl, onConsumed = viewModel::onLaunchUrlConsumed)
    LaunchedEffect(state.addedRemoteName) {
        if (state.addedRemoteName != null) viewModel.consumeAddedRemote()
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent(),
    ) { uri ->
        if (uri != null) uriToImport = uri
    }

    // Export writes the rclone.conf (plain or encrypted) to a user-chosen document.
    // A null uri means the user cancelled the system create-document picker — no-op.
    // stagedExportPassphrase is consumed here and zeroed by the VM/crypto layer.
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        if (uri != null) {
            if (stagedExportRedacted) {
                viewModel.exportConfigToUri(uri, redacted = true)
            } else {
                viewModel.exportConfigToUri(uri, stagedExportPassphrase)
            }
        } else {
            stagedExportPassphrase?.fill(' ')
        }
        stagedExportPassphrase = null
        stagedExportRedacted = false
    }

    // Single-remote export launcher: writes one remote's section to a user-chosen document.
    val singleRemoteExportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        val name = stagedSingleExportRemote
        val redacted = stagedSingleExportRedacted
        if (uri != null && name != null) {
            viewModel.exportRemoteSectionToUri(name, uri, redacted)
        }
        stagedSingleExportRemote = null
        stagedSingleExportRedacted = false
    }

    ObserveRemotesMessage(
        message = state.message,
        snackbar = snackbar,
        onClear = viewModel::clearMessage,
    )

    val sheetOverlayOpen = state.addSheetOpen || state.editMode != null
    Scaffold(
        modifier = Modifier.hiddenBehindSheet(sheetOverlayOpen),
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.remotes_title)) },
                actions = {
                    TextButton(onClick = { onOpenBrowser(null) }) {
                        Text(stringResource(R.string.remotes_action_browse))
                    }
                    TextButton(onClick = { importLauncher.launch("*/*") }) {
                        Text(stringResource(R.string.remotes_action_import))
                    }
                    TextButton(onClick = { showExportDialog = true }) {
                        Text(stringResource(R.string.remotes_action_export))
                    }
                },
            )
        },
        snackbarHost = { if (!sheetOverlayOpen) SnackbarHost(snackbar) },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = viewModel::openAddSheet,
                expanded = fabExpanded,
                icon = { Icon(Icons.Filled.Add, contentDescription = null) },
                text = { Text(stringResource(R.string.remotes_fab_label)) },
            )
        },
    ) { padding ->
        val loadingCd = stringResource(R.string.remotes_cd_loading)

        if (shouldShowOAuthProgressDialog(state)) {
            OAuthInProgressDialog(onCancel = viewModel::cancelOAuth)
        }

        PullToRefreshBox(
            isRefreshing = state.refreshing,
            onRefresh = { viewModel.refresh() },
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            when {
                state.refreshing && state.remotes.isEmpty() -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(
                            modifier = Modifier.semantics {
                                contentDescription = loadingCd
                            },
                        )
                    }
                }
                state.remotes.isEmpty() -> {
                    EmptyState(
                        icon = Icons.Filled.CloudOff,
                        title = stringResource(R.string.remotes_empty_title),
                        body = stringResource(R.string.remotes_empty_body),
                        action = {
                            Button(onClick = viewModel::openAddSheet) {
                                Text(stringResource(R.string.remotes_empty_action_add))
                            }
                            TextButton(onClick = { importLauncher.launch("*/*") }) {
                                Text(stringResource(R.string.remotes_empty_action_import))
                            }
                        },
                    )
                }
                else -> {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(VirgaSpacing.md),
                        verticalArrangement = Arrangement.spacedBy(VirgaSpacing.sm),
                    ) {
                        items(state.remotes, key = { it.name }) { remote ->
                            // Key on quotaEpoch too: a pull-to-refresh bumps the epoch
                            // so this re-fires even though the card stays composed.
                            LaunchedEffect(remote.name, state.quotaEpoch) {
                                viewModel.fetchQuota(remote.name)
                            }
                            RemoteCard(
                                remote = remote,
                                onOpenBrowser = { onOpenBrowser(remote.name) },
                                onCreateTask = onCreateTask,
                                onDelete = { remoteToDelete = remote },
                                onTestConnectivity = { viewModel.testConnectivity(remote.name) },
                                onDedupe = { remoteToDedupe = remote },
                                onEdit = { viewModel.beginEditRemote(remote.name) },
                                onRename = { viewModel.beginRenameRemote(remote.name) },
                                onReauth = { viewModel.reauthRemote(remote.name) },
                                onSignOut = { viewModel.signOutRemote(remote.name) },
                                onExport = { viewModel.beginSingleRemoteExport(remote.name) },
                                quota = state.quotas[remote.name],
                                quotaLoading = remote.name in state.quotaLoading,
                                connectivity = state.connectivityResults[remote.name],
                                connectivityTesting = remote.name in state.connectivityTesting,
                            )
                        }
                    }
                }
            }
        }
    }

    remoteToDelete?.let { remote ->
        AlertDialog(
            onDismissRequest = { remoteToDelete = null },
            title = { Text(stringResource(R.string.remotes_delete_dialog_title)) },
            text = {
                Text(stringResource(R.string.remotes_delete_dialog_body, remote.name))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.deleteRemote(remote.name)
                        remoteToDelete = null
                    },
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error,
                    ),
                ) { Text(stringResource(R.string.remotes_delete_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { remoteToDelete = null }) {
                    Text(stringResource(R.string.remotes_delete_cancel))
                }
            },
        )
    }

    remoteToDedupe?.let { remote ->
        DedupeConfirmDialog(
            remoteName = remote.name,
            onConfirm = {
                viewModel.dedupeRemote(remote.name)
                remoteToDedupe = null
            },
            onDismiss = { remoteToDedupe = null },
        )
    }

    if (showExportDialog) {
        ExportConfigDialog(
            onConfirmEncrypted = { passphrase ->
                showExportDialog = false
                stagedExportPassphrase = passphrase
                stagedExportRedacted = false
                exportLauncher.launch("virga-config.virgaenc")
            },
            onConfirmRaw = {
                showExportDialog = false
                stagedExportPassphrase = null
                stagedExportRedacted = false
                exportLauncher.launch("rclone.conf")
            },
            onConfirmRedacted = {
                showExportDialog = false
                stagedExportPassphrase = null
                stagedExportRedacted = true
                exportLauncher.launch("rclone-redacted.conf")
            },
            onDismiss = { showExportDialog = false },
        )
    }

    uriToImport?.let { uri ->
        ImportModeDialog(
            onConfirmReplace = {
                viewModel.importConfigFromUri(uri, mergeMode = false)
                uriToImport = null
            },
            onConfirmMerge = {
                viewModel.importConfigFromUri(uri, mergeMode = true)
                uriToImport = null
            },
            onDismiss = { uriToImport = null },
        )
    }

    // Shown after the wipe-confirm when the selected file is an encrypted container.
    // The VM sets pendingEncryptedImport; wrong-passphrase feedback arrives via snackbar
    // while the dialog stays open so the user can retry.
    state.pendingEncryptedImport?.let { uri ->
        ImportPassphraseDialog(
            onConfirm = { passphrase -> viewModel.importConfigFromUri(uri, passphrase) },
            onDismiss = { viewModel.dismissImportPassphrase() },
        )
    }

    // Single-remote export dialog — shown when the overflow menu "Export this remote" is tapped.
    state.singleExportRemote?.let { remoteName ->
        // rclone allows ':' and other chars that are invalid in SAF document names;
        // sanitize for the suggested filename only (the dialog still shows the real name).
        val safeName = remoteName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        SingleRemoteExportDialog(
            remoteName = remoteName,
            onConfirmRaw = {
                viewModel.dismissSingleRemoteExport()
                stagedSingleExportRemote = remoteName
                stagedSingleExportRedacted = false
                singleRemoteExportLauncher.launch("$safeName.conf")
            },
            onConfirmRedacted = {
                viewModel.dismissSingleRemoteExport()
                stagedSingleExportRemote = remoteName
                stagedSingleExportRedacted = true
                singleRemoteExportLauncher.launch("$safeName-redacted.conf")
            },
            onDismiss = { viewModel.dismissSingleRemoteExport() },
        )
    }

    state.editMode?.let { editMode ->
        BoundEditRemoteDialog(
            viewModel = viewModel,
            state = state,
            editMode = editMode,
            providersLoaded = providersLoaded,
        )
    }

    // Rename dialog — mutually exclusive with edit (beginRenameRemote clears editMode).
    state.renameTarget?.let { oldName ->
        RenameRemoteDialog(
            oldName = oldName,
            inFlight = state.renameInFlight,
            onConfirm = { newName, onError ->
                viewModel.submitRename(oldName, newName, onError)
            },
            onDismiss = { viewModel.dismissRenameRemote() },
        )
    }

    // Edit takes precedence: never stack the add + edit sheets if both are somehow set.
    if (state.addSheetOpen && state.editMode == null) {
        BoundAddRemoteDialog(
            viewModel = viewModel,
            state = state,
            providersLoaded = providersLoaded,
            onDismiss = viewModel::dismissAddSheet,
        )
    }

    if (sheetOverlayOpen) {
        OverlaySnackbarHost(snackbar = snackbar)
    }
}

/**
 * Confirms a dedupe operation on [remoteName]. Destructive (removes duplicate files),
 * so the confirm button is error-tinted. 4 params — within Codacy's composable limit.
 */
@Composable
internal fun DedupeConfirmDialog(
    remoteName: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.remotes_dedupe_confirm_title, remoteName)) },
        text = { Text(stringResource(R.string.remotes_dedupe_confirm_body, remoteName)) },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                colors = androidx.compose.material3.ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.colorScheme.error,
                ),
            ) { Text(stringResource(R.string.remotes_dedupe_confirm_action)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.remotes_dedupe_cancel))
            }
        },
    )
}

/**
 * Confirms a config import, which REPLACES every existing remote (remotes absent
 * from the imported file are removed). Destructive, so the confirm button is
 * error-tinted, mirroring the delete-remote dialog. [onConfirm] runs the import;
 * [onDismiss] backs out. Internal (not private) so it can be exercised directly
 * in tests — the picker that opens it can't be driven under Robolectric.
 */
@Composable
internal fun ImportConfirmDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.remotes_import_dialog_title)) },
        text = { Text(stringResource(R.string.remotes_import_dialog_body)) },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                colors = ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.colorScheme.error,
                ),
            ) { Text(stringResource(R.string.remotes_import_dialog_confirm)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.remotes_delete_cancel))
            }
        },
    )
}

// ---------------------------------------------------------------------------
// Previews
// ---------------------------------------------------------------------------

@Preview(name = "RemoteCard light", showBackground = true)
@Preview(name = "RemoteCard dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun RemoteCardPreview() {
    Surface {
        RemoteCard(
            remote = Remote(name = "gdrive", type = "drive"),
            onOpenBrowser = { },
            onCreateTask = {},
            onDelete = {},
        )
    }
}
