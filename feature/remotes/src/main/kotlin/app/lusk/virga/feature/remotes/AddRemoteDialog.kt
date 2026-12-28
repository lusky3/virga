package app.lusk.virga.feature.remotes

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import app.lusk.virga.core.common.validation.isValidRemoteName
import app.lusk.virga.core.designsystem.back.DismissOnBack
import app.lusk.virga.core.designsystem.component.VirgaBottomSheet
import app.lusk.virga.core.designsystem.theme.VirgaSpacing
import app.lusk.virga.core.rclone.PickerEntry
import app.lusk.virga.core.rclone.SetupKind
import app.lusk.virga.core.rclone.oauth.OAuthProviders

/**
 * Bottom sheet for adding or editing a cloud account.
 *
 * All form inputs — including passwords, keys, and tokens — live in ViewModel
 * memory via [AddRemoteDraft] / [EditRemoteDraft] (or plain `remember` for
 * standalone callers) so they survive rotation without ever touching Android's
 * saved instance state Bundle.
 */
@Composable
internal fun AddRemoteDialog(
    state: AddRemoteDialogState,
    callbacks: AddRemoteDialogCallbacks,
) {
    LaunchedEffect(Unit) { callbacks.onEnsureProviders() }

    var localDraft by remember { mutableStateOf(state.draft) }
    val draft = if (callbacks.onUpdateDraft != null) state.draft else localDraft
    val updateDraft: ((AddRemoteDraft) -> AddRemoteDraft) -> Unit =
        callbacks.onUpdateDraft ?: { transform -> localDraft = transform(localDraft) }

    var localEditDraft by remember { mutableStateOf(state.editDraft) }
    val editDraft = if (callbacks.onUpdateEditDraft != null) state.editDraft else localEditDraft
    val updateEditDraft: ((EditRemoteDraft) -> EditRemoteDraft) -> Unit =
        callbacks.onUpdateEditDraft ?: { transform -> localEditDraft = transform(localEditDraft) }

    val resolvedState = state.copy(draft = draft, editDraft = editDraft)
    val resolvedCallbacks = callbacks.copy(
        onUpdateDraft = updateDraft,
        onUpdateEditDraft = updateEditDraft,
    )

    VirgaBottomSheet(
        onDismiss = callbacks.onDismiss,
        scrimDescription = stringResource(R.string.remotes_sheet_dismiss),
    ) {
        val editMode = resolvedState.editMode
        if (editMode == null && draft.step != AddStep.Picker) {
            DismissOnBack { updateDraft { it.withStep(AddStep.Picker) } }
        }
        if (editMode != null) {
            EditRemoteContent(
                editMode = editMode,
                state = resolvedState,
                callbacks = resolvedCallbacks,
            )
        } else {
            AddRemoteContent(
                state = resolvedState,
                callbacks = resolvedCallbacks,
            )
        }
    }
}

@Composable
private fun AddRemoteContent(
    state: AddRemoteDialogState,
    callbacks: AddRemoteDialogCallbacks,
) {
    val draft = state.draft
    val updateDraft = callbacks.onUpdateDraft ?: {}
    val nameValid = draft.name.isBlank() || isValidRemoteName(draft.name)
    val nameUsable = draft.name.isNotBlank() && nameValid
    val providersLoading = state.providersLoaded == null

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = VirgaSpacing.lg, vertical = VirgaSpacing.sm)
            .padding(bottom = VirgaSpacing.lg),
        verticalArrangement = Arrangement.spacedBy(VirgaSpacing.sm),
    ) {
        Text(
            stringResource(R.string.remotes_add_dialog_title),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(bottom = VirgaSpacing.sm),
        )
        RemoteNameField(
            name = draft.name,
            nameValid = nameValid,
            onNameChange = { v -> updateDraft { it.copy(name = v) } },
        )
        when {
            draft.step == AddStep.Picker && providersLoading -> {
                Box(Modifier.fillMaxWidth().padding(VirgaSpacing.xl), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }
            draft.step == AddStep.Picker && state.pickerEntries != null -> {
                AddRemotePickerStep(state = state, nameUsable = nameUsable, callbacks = callbacks)
            }
            draft.step is AddStep.WrapperPlaceholder -> {
                AddRemoteWrapperStep(
                    wrapperType = draft.step.type,
                    state = state,
                    nameUsable = nameUsable,
                    callbacks = callbacks,
                )
            }
            else -> AddRemoteCredentialStep(state = state, nameUsable = nameUsable, callbacks = callbacks)
        }
    }
}

@Composable
private fun RemoteNameField(
    name: String,
    nameValid: Boolean,
    onNameChange: (String) -> Unit,
) {
    val nameError = when {
        name.isBlank() -> null
        name.length > 64 -> stringResource(R.string.remotes_add_name_too_long)
        name.any { it in '\u0000'..'\u001F' } -> stringResource(R.string.remotes_add_name_control_chars)
        else -> null
    }
    OutlinedTextField(
        value = name,
        onValueChange = onNameChange,
        label = { Text(stringResource(R.string.remotes_add_field_name)) },
        isError = !nameValid,
        supportingText = if (!nameValid) {
            { Text(nameError ?: stringResource(R.string.remotes_add_name_invalid)) }
        } else {
            null
        },
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.None,
            autoCorrectEnabled = false,
        ),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun AddRemotePickerStep(
    state: AddRemoteDialogState,
    nameUsable: Boolean,
    callbacks: AddRemoteDialogCallbacks,
) {
    val updateDraft = callbacks.onUpdateDraft ?: {}
    if (state.oauthProviders.isNotEmpty()) {
        ByoKeysSection(
            state = ByoKeysSectionState(
                providers = state.oauthProviders,
                customClientIds = state.customClientIds,
                draft = state.draft.byo,
            ),
            callbacks = ByoKeysSectionCallbacks(
                onDraftChange = { byo -> updateDraft { it.copy(byo = byo) } },
                onSaveClientId = callbacks.onSaveClientId,
                onClearClientId = callbacks.onClearClientId,
                onSaveClientSecret = callbacks.onSaveClientSecret,
                onClearClientSecret = callbacks.onClearClientSecret,
            ),
        )
    }
    ProviderPicker(
        state = ProviderPickerState(
            entries = state.pickerEntries.orEmpty(),
            setupKindFor = callbacks.setupKindFor,
            selectionEnabled = nameUsable,
            query = state.draft.pickerQuery,
        ),
        onQueryChange = { q -> updateDraft { it.copy(pickerQuery = q) } },
        onSelect = { entry -> handlePickerSelection(entry, state, callbacks) },
        modifier = Modifier.fillMaxWidth(),
    )
}

private fun handlePickerSelection(
    entry: PickerEntry,
    state: AddRemoteDialogState,
    callbacks: AddRemoteDialogCallbacks,
) {
    val updateDraft = callbacks.onUpdateDraft ?: {}
    when (val kind = callbacks.setupKindFor(entry.type)) {
        is SetupKind.OAuth -> {
            val provider = if (kind.bundled) {
                OAuthProviders.All.firstOrNull { it.type == entry.type }
            } else {
                null
            }
            if (provider != null) {
                updateDraft { it.withType(entry.type) }
                callbacks.onOAuth(provider, state.draft.name)
            } else {
                val nextStep = AddStep.CredentialForm(
                    type = entry.type,
                    description = entry.description,
                    isOAuthByok = !kind.bundled,
                )
                updateDraft { it.withType(entry.type).withStep(nextStep) }
            }
        }
        SetupKind.Credential -> {
            val nextStep = AddStep.CredentialForm(entry.type, entry.description)
            updateDraft { it.withType(entry.type).withStep(nextStep) }
        }
        SetupKind.Wrapper -> {
            val nextStep = AddStep.WrapperPlaceholder(entry.type)
            updateDraft { it.withType(entry.type).withStep(nextStep) }
        }
    }
}

@Composable
private fun AddRemoteWrapperStep(
    wrapperType: String,
    state: AddRemoteDialogState,
    nameUsable: Boolean,
    callbacks: AddRemoteDialogCallbacks,
) {
    val draft = state.draft
    val updateDraft = callbacks.onUpdateDraft ?: {}
    val isWrapperCrypt = wrapperType.equals("crypt", ignoreCase = true)
    val isUnion = wrapperType.equals("union", ignoreCase = true)
    val wrapperOptions = remember(wrapperType, state.providersLoaded) {
        callbacks.allOptionsForBackend(wrapperType)
    }
    val wrapperTypedValues = remember(draft.wrapperTypedValues) {
        DraftMutableMap(draft.wrapperTypedValues) { updated ->
            updateDraft { it.copy(wrapperTypedValues = updated) }
        }
    }
    WrapperForm(
        wrapperType = wrapperType,
        existingRemotes = state.existingRemotes,
        schemaOptions = wrapperOptions,
        selectedRemote = draft.wrapperSelectedRemote,
        onRemoteSelected = { v -> updateDraft { it.copy(wrapperSelectedRemote = v) } },
        selectedRemotes = draft.wrapperSelectedRemotes,
        onRemotesChanged = { v -> updateDraft { it.copy(wrapperSelectedRemotes = v) } },
        typedValues = wrapperTypedValues,
        showAdvanced = draft.wrapperShowAdvanced,
        onToggleAdvanced = { updateDraft { it.copy(wrapperShowAdvanced = !it.wrapperShowAdvanced) } },
        cryptBaseRemote = draft.cryptBaseRemote,
        onCryptBaseRemoteSelected = { v -> updateDraft { it.copy(cryptBaseRemote = v) } },
        cryptBasePath = draft.cryptBasePath,
        onCryptBasePathChange = { v -> updateDraft { it.copy(cryptBasePath = v) } },
        cryptPassword = draft.cryptPass,
        onCryptPasswordChange = { v -> updateDraft { it.copy(cryptPass = v) } },
        cryptSalt = draft.cryptSalt,
        onCryptSaltChange = { v -> updateDraft { it.copy(cryptSalt = v) } },
    )
    WrapperStepFooter(
        wrapperType = wrapperType,
        nameUsable = nameUsable,
        state = state,
        callbacks = callbacks,
    )
}

@Composable
private fun WrapperStepFooter(
    wrapperType: String,
    nameUsable: Boolean,
    state: AddRemoteDialogState,
    callbacks: AddRemoteDialogCallbacks,
) {
    val isWrapperCrypt = wrapperType.equals("crypt", ignoreCase = true)
    val isUnion = wrapperType.equals("union", ignoreCase = true)
    val draft = state.draft
    val updateDraft = callbacks.onUpdateDraft ?: {}
    if (state.error != null) {
        Text(state.error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = callbacks.onEnsureProviders) {
            Text(stringResource(R.string.remotes_retry))
        }
    }
    val canCreate = nameUsable && when {
        isWrapperCrypt -> draft.cryptBaseRemote.isNotBlank() && draft.cryptPass.isNotBlank()
        isUnion -> draft.wrapperSelectedRemotes.isNotEmpty()
        else -> draft.wrapperSelectedRemote.isNotBlank()
    }
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        TextButton(onClick = { updateDraft { it.withStep(AddStep.Picker) } }) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, null)
            Text(stringResource(R.string.remotes_back))
        }
        TextButton(
            onClick = {
                if (isWrapperCrypt) {
                    callbacks.onCryptConfirm(
                        draft.name.trim(),
                        draft.cryptBaseRemote,
                        draft.cryptBasePath,
                        draft.cryptPass,
                        draft.cryptSalt,
                    )
                } else {
                    val paramsText = buildWrapperParams(
                        isUnion = isUnion,
                        selectedRemote = draft.wrapperSelectedRemote,
                        selectedRemotes = draft.wrapperSelectedRemotes,
                        typedValues = draft.wrapperTypedValues,
                    )
                    callbacks.onWrapperConfirm(draft.name.trim(), wrapperType, paramsText)
                }
            },
            enabled = canCreate,
        ) { Text(stringResource(R.string.remotes_add_create)) }
    }
}

@Composable
private fun AddRemoteCredentialStep(
    state: AddRemoteDialogState,
    nameUsable: Boolean,
    callbacks: AddRemoteDialogCallbacks,
) {
    val draft = state.draft
    val updateDraft = callbacks.onUpdateDraft ?: {}
    val schemaOptions = remember(draft.type, state.providersLoaded) {
        callbacks.allOptionsForBackend(draft.type.trim())
    }
    val typedValues = remember(draft.typedValues) {
        DraftMutableMap(draft.typedValues) { updated ->
            updateDraft { it.copy(typedValues = updated) }
        }
    }
    val formStep = draft.step as? AddStep.CredentialForm
    CredentialFormSection(
        state = CredentialFormState(
            draft = draft,
            nameUsable = nameUsable,
            isOAuthByok = formStep?.isOAuthByok == true,
            isCrypt = draft.type.trim().equals("crypt", ignoreCase = true),
            usePicker = state.pickerEntries != null,
            schemaOptions = schemaOptions,
            typedValues = typedValues,
            oauthProviders = state.oauthProviders,
            customClientIds = state.customClientIds,
            existingRemotes = state.existingRemotes,
            error = state.error,
            oauthInProgress = state.oauthInProgress,
            daemonOAuthTokenPrompt = state.daemonOAuthTokenPrompt,
            daemonOAuthFieldPrompt = state.daemonOAuthFieldPrompt,
            providerDisplayName = formStep?.description.orEmpty(),
        ),
        callbacks = toCredentialFormCallbacks(updateDraft, callbacks),
    )
}

private fun toCredentialFormCallbacks(
    updateDraft: ((AddRemoteDraft) -> AddRemoteDraft) -> Unit,
    callbacks: AddRemoteDialogCallbacks,
): CredentialFormCallbacks = CredentialFormCallbacks(
    onUpdateDraft = updateDraft,
    onEnsureProviders = callbacks.onEnsureProviders,
    onBack = { updateDraft { it.withStep(AddStep.Picker) } },
    onDismiss = callbacks.onDismiss,
    onOAuth = callbacks.onOAuth,
    onManualConfirm = callbacks.onManualConfirm,
    onCryptConfirm = callbacks.onCryptConfirm,
    onDaemonOAuth = callbacks.onDaemonOAuth,
    onDaemonOAuthDesktop = callbacks.onDaemonOAuthDesktop,
    onSubmitDaemonOAuthToken = callbacks.onSubmitDaemonOAuthToken,
    onSubmitDaemonOAuthFieldAnswer = callbacks.onSubmitDaemonOAuthFieldAnswer,
    onCancelDaemonOAuth = callbacks.onCancelDaemonOAuth,
    onSaveClientId = callbacks.onSaveClientId,
    onClearClientId = callbacks.onClearClientId,
    onSaveClientSecret = callbacks.onSaveClientSecret,
    onClearClientSecret = callbacks.onClearClientSecret,
)

/**
 * Builds the key=value parameter text for a wrapper remote.
 * Union uses `upstreams = remote1: remote2:`, others use `remote = name:`.
 */
private fun buildWrapperParams(
    isUnion: Boolean,
    selectedRemote: String,
    selectedRemotes: Set<String>,
    typedValues: Map<String, String>,
): String {
    val baseParam = if (isUnion) {
        "upstreams=" + selectedRemotes.joinToString(" ") { "$it:" }
    } else {
        "remote=$selectedRemote:"
    }
    val extras = typedValues.entries
        .filter { (_, v) -> v.isNotBlank() }
        .joinToString("\n") { (k, v) -> "$k=$v" }
    return if (extras.isBlank()) baseParam else "$baseParam\n$extras"
}
