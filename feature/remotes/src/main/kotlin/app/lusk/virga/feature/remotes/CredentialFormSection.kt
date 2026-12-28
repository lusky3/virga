package app.lusk.virga.feature.remotes

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import app.lusk.virga.core.common.model.Remote
import app.lusk.virga.core.common.model.RemoteOption
import app.lusk.virga.core.designsystem.theme.VirgaSpacing
import app.lusk.virga.core.rclone.oauth.OAuthProvider

/** State inputs for [CredentialFormSection]. */
internal data class CredentialFormState(
    val draft: AddRemoteDraft,
    val nameUsable: Boolean,
    val isOAuthByok: Boolean,
    val isCrypt: Boolean,
    val usePicker: Boolean,
    val schemaOptions: List<RemoteOption>?,
    val typedValues: MutableMap<String, String>,
    val oauthProviders: List<OAuthProvider>,
    val customClientIds: Map<String, String>,
    val existingRemotes: List<Remote>,
    val error: String?,
    val oauthInProgress: Boolean,
    val daemonOAuthTokenPrompt: String?,
    val daemonOAuthFieldPrompt: DaemonOAuthFieldPrompt?,
    val providerDisplayName: String = "",
)

/** Callbacks for [CredentialFormSection]. */
internal data class CredentialFormCallbacks(
    val onUpdateDraft: ((AddRemoteDraft) -> AddRemoteDraft) -> Unit,
    val onEnsureProviders: () -> Unit,
    val onBack: () -> Unit,
    val onDismiss: () -> Unit,
    val onOAuth: (provider: OAuthProvider, name: String) -> Unit,
    val onManualConfirm: (name: String, type: String, params: Map<String, String>) -> Unit,
    val onCryptConfirm: (name: String, baseRemote: String, basePath: String, password: String, salt: String) -> Unit,
    val onDaemonOAuth: (type: String, name: String, clientId: String?, clientSecret: String?) -> Unit,
    val onDaemonOAuthDesktop: (type: String, name: String, clientId: String?, clientSecret: String?) -> Unit = { _, _, _, _ -> },
    val onSubmitDaemonOAuthToken: (String) -> Unit,
    val onSubmitDaemonOAuthFieldAnswer: (String) -> Unit,
    val onCancelDaemonOAuth: () -> Unit,
    val onSaveClientId: (providerId: String, clientId: String) -> Unit,
    val onClearClientId: (providerId: String) -> Unit,
    val onSaveClientSecret: (providerId: String, secret: String) -> Unit = { _, _ -> },
    val onClearClientSecret: (providerId: String) -> Unit = { _ -> },
)

/**
 * The credential-form step of [AddRemoteDialog]: typed schema fields (or the
 * freeform textarea fallback), the crypt wizard, the daemon-OAuth form, and —
 * when the provider picker is unavailable ([CredentialFormState.usePicker] is
 * false) — the legacy OAuth chips / BYO keys / type dropdown.
 */
@Composable
internal fun CredentialFormSection(
    state: CredentialFormState,
    callbacks: CredentialFormCallbacks,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(VirgaSpacing.sm),
    ) {
        if (!state.isCrypt && !state.usePicker) {
            LegacyOAuthHeader(state = state, callbacks = callbacks)
        }
        if (!state.usePicker) {
            LegacyTypeDropdown(
                type = state.draft.type,
                onTypeChange = { t -> callbacks.onUpdateDraft { it.withType(t) } },
            )
        }
        if (state.isOAuthByok) {
            DaemonOAuthSection(state = state, callbacks = callbacks)
        } else {
            ManualCredentialBody(state = state, callbacks = callbacks)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LegacyOAuthHeader(
    state: CredentialFormState,
    callbacks: CredentialFormCallbacks,
) {
    Text(
        stringResource(R.string.remotes_add_sign_in_with),
        style = MaterialTheme.typography.labelLarge,
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(VirgaSpacing.sm)) {
        state.oauthProviders.forEach { provider ->
            val custom = provider.id in state.customClientIds
            AssistChip(
                onClick = { callbacks.onOAuth(provider, state.draft.name) },
                enabled = state.nameUsable,
                label = {
                    Text(
                        if (custom) stringResource(R.string.remotes_byo_chip_custom, provider.displayName)
                        else provider.displayName,
                    )
                },
            )
        }
    }
    ByoKeysSection(
        state = ByoKeysSectionState(
            providers = state.oauthProviders,
            customClientIds = state.customClientIds,
            draft = state.draft.byo,
        ),
        callbacks = ByoKeysSectionCallbacks(
            onDraftChange = { byo -> callbacks.onUpdateDraft { it.copy(byo = byo) } },
            onSaveClientId = callbacks.onSaveClientId,
            onClearClientId = callbacks.onClearClientId,
            onSaveClientSecret = callbacks.onSaveClientSecret,
            onClearClientSecret = callbacks.onClearClientSecret,
        ),
    )
    HorizontalDivider()
    Text(
        stringResource(R.string.remotes_add_or_manual),
        style = MaterialTheme.typography.labelLarge,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LegacyTypeDropdown(
    type: String,
    onTypeChange: (String) -> Unit,
) {
    var typeMenuExpanded by remember { mutableStateOf(false) }
    val filteredBackends = remember(type) {
        val q = type.trim().lowercase()
        if (q.isEmpty()) RcloneBackendTypes
        else RcloneBackendTypes.filter { (id, label) ->
            id.contains(q) || label.lowercase().contains(q)
        }
    }
    ExposedDropdownMenuBox(
        expanded = typeMenuExpanded,
        onExpandedChange = { typeMenuExpanded = it },
    ) {
        OutlinedTextField(
            value = type,
            onValueChange = { onTypeChange(it); typeMenuExpanded = true },
            label = { Text(stringResource(R.string.remotes_add_field_type)) },
            trailingIcon = {
                ExposedDropdownMenuDefaults.TrailingIcon(expanded = typeMenuExpanded)
            },
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.None,
                autoCorrectEnabled = false,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryEditable),
        )
        if (filteredBackends.isNotEmpty()) {
            ExposedDropdownMenu(
                expanded = typeMenuExpanded,
                onDismissRequest = { typeMenuExpanded = false },
            ) {
                LegacyTypeMenuItems(
                    backends = filteredBackends,
                    onSelect = { id -> onTypeChange(id); typeMenuExpanded = false },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LegacyTypeMenuItems(
    backends: List<Pair<String, String>>,
    onSelect: (String) -> Unit,
) {
    backends.forEach { (id, label) ->
        DropdownMenuItem(
            text = {
                Column {
                    Text(label, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        id,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            onClick = { onSelect(id) },
            contentPadding = ExposedDropdownMenuDefaults.ItemContentPadding,
        )
    }
}

@Composable
private fun DaemonOAuthSection(
    state: CredentialFormState,
    callbacks: CredentialFormCallbacks,
) {
    val draft = state.draft
    val trimmedType = draft.type.trim()
    val trimmedName = draft.name.trim()
    DaemonOAuthForm(
        state = DaemonOAuthFormState(
            providerName = state.providerDisplayName.ifBlank { trimmedType },
            nameUsable = state.nameUsable,
            oauthInProgress = state.oauthInProgress,
            tokenPrompt = state.daemonOAuthTokenPrompt,
            fieldPrompt = state.daemonOAuthFieldPrompt,
            draft = draft.daemon,
        ),
        callbacks = DaemonOAuthFormCallbacks(
            onDraftChange = { d -> callbacks.onUpdateDraft { it.copy(daemon = d) } },
            onConnect = { clientId, clientSecret ->
                callbacks.onDaemonOAuth(
                    trimmedType,
                    trimmedName,
                    clientId.ifBlank { null },
                    clientSecret.ifBlank { null },
                )
            },
            onSubmitToken = callbacks.onSubmitDaemonOAuthToken,
            onSubmitFieldAnswer = callbacks.onSubmitDaemonOAuthFieldAnswer,
            onCancel = callbacks.onCancelDaemonOAuth,
            onUseDesktopAuth = { clientId, clientSecret ->
                callbacks.onDaemonOAuthDesktop(
                    trimmedType,
                    trimmedName,
                    clientId.ifBlank { null },
                    clientSecret.ifBlank { null },
                )
            },
        ),
        modifier = Modifier.fillMaxWidth(),
    )
    if (state.usePicker && !state.oauthInProgress) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = callbacks.onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, null)
                Text(stringResource(R.string.remotes_back))
            }
        }
    }
}

@Composable
private fun ManualCredentialBody(
    state: CredentialFormState,
    callbacks: CredentialFormCallbacks,
) {
    val draft = state.draft
    when {
        state.isCrypt -> CryptRemoteForm(
            existingRemotes = state.existingRemotes,
            selectedBaseRemote = draft.cryptBaseRemote,
            onBaseRemoteSelected = { v -> callbacks.onUpdateDraft { it.copy(cryptBaseRemote = v) } },
            basePath = draft.cryptBasePath,
            onBasePathChange = { v -> callbacks.onUpdateDraft { it.copy(cryptBasePath = v) } },
            password = draft.cryptPass,
            onPasswordChange = { v -> callbacks.onUpdateDraft { it.copy(cryptPass = v) } },
            salt = draft.cryptSalt,
            onSaltChange = { v -> callbacks.onUpdateDraft { it.copy(cryptSalt = v) } },
        )
        state.schemaOptions != null -> TypedOptionFields(
            options = state.schemaOptions,
            values = state.typedValues,
            showAdvanced = draft.showAdvanced,
            onToggleAdvanced = { callbacks.onUpdateDraft { it.copy(showAdvanced = !it.showAdvanced) } },
            backendType = draft.type.trim().ifEmpty { null },
        )
        else -> OutlinedTextField(
            value = draft.params,
            onValueChange = { v -> callbacks.onUpdateDraft { it.copy(params = v) } },
            label = { Text(stringResource(R.string.remotes_add_field_params)) },
            placeholder = { Text(stringResource(R.string.remotes_add_params_placeholder)) },
            supportingText = { Text(stringResource(R.string.remotes_add_params_supporting)) },
            minLines = 3,
            modifier = Modifier.fillMaxWidth(),
        )
    }
    if (state.error != null) {
        Text(
            state.error,
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall,
        )
        TextButton(onClick = callbacks.onEnsureProviders) {
            Text(stringResource(R.string.remotes_retry))
        }
    }
    ManualCredentialActions(state = state, callbacks = callbacks)
}

@Composable
private fun ManualCredentialActions(
    state: CredentialFormState,
    callbacks: CredentialFormCallbacks,
) {
    val draft = state.draft
    val canCreate = if (state.isCrypt) {
        state.nameUsable && draft.cryptBaseRemote.isNotBlank() && draft.cryptPass.isNotBlank()
    } else {
        val formValid = state.schemaOptions
            ?.filter { it.required }
            ?.all { opt -> (state.typedValues[opt.name] ?: opt.default.orEmpty()).isNotBlank() }
            ?: true
        state.nameUsable && draft.type.isNotBlank() && formValid
    }
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        if (state.usePicker) {
            TextButton(onClick = callbacks.onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, null)
                Text(stringResource(R.string.remotes_back))
            }
        } else {
            TextButton(onClick = callbacks.onDismiss) { Text(stringResource(R.string.remotes_add_cancel)) }
        }
        TextButton(
            onClick = { submitManualForm(state, callbacks) },
            enabled = canCreate,
        ) { Text(stringResource(R.string.remotes_add_create)) }
    }
}

private fun submitManualForm(
    state: CredentialFormState,
    callbacks: CredentialFormCallbacks,
) {
    val draft = state.draft
    if (state.isCrypt) {
        callbacks.onCryptConfirm(
            draft.name.trim(),
            draft.cryptBaseRemote,
            draft.cryptBasePath,
            draft.cryptPass,
            draft.cryptSalt,
        )
    } else {
        val paramsMap = if (state.schemaOptions != null) {
            state.typedValues.entries
                .filter { (_, v) -> v.isNotBlank() }
                .associate { (k, v) -> k to v }
        } else {
            parseFreeformParams(draft.params)
        }
        callbacks.onManualConfirm(draft.name, draft.type, paramsMap)
    }
}

private fun parseFreeformParams(params: String): Map<String, String> =
    params.lines().mapNotNull { line ->
        val idx = line.indexOf('=')
        if (idx <= 0) null
        else line.substring(0, idx).trim() to line.substring(idx + 1).trim()
    }.toMap()
