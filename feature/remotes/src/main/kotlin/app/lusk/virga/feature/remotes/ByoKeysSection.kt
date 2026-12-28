package app.lusk.virga.feature.remotes

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import app.lusk.virga.core.designsystem.theme.VirgaSpacing
import app.lusk.virga.core.rclone.oauth.OAuthProvider
import app.lusk.virga.core.rclone.oauth.OAuthProviders

/** State inputs for [ByoKeysSection]. */
internal data class ByoKeysSectionState(
    val providers: List<OAuthProvider>,
    val customClientIds: Map<String, String>,
    val draft: ByoKeysDraft = ByoKeysDraft(),
)

/** Callbacks for [ByoKeysSection]. */
internal data class ByoKeysSectionCallbacks(
    /** When non-null, draft state is hoisted to [RemotesViewModel] memory. */
    val onDraftChange: ((ByoKeysDraft) -> Unit)? = null,
    val onSaveClientId: (providerId: String, clientId: String) -> Unit,
    val onClearClientId: (providerId: String) -> Unit,
    val onSaveClientSecret: (providerId: String, secret: String) -> Unit = { _, _ -> },
    val onClearClientSecret: (providerId: String) -> Unit = { _ -> },
)

/**
 * Expandable "bring your own OAuth keys" section. Shown on the provider picker
 * step (even when built-in keys exist) and in the legacy fallback when the
 * provider schema fails to load.
 */
@Composable
internal fun ByoKeysSection(
    state: ByoKeysSectionState,
    callbacks: ByoKeysSectionCallbacks,
) {
    var localDraft by remember { mutableStateOf(state.draft) }
    val draft = if (callbacks.onDraftChange != null) state.draft else localDraft
    val updateDraft: (ByoKeysDraft) -> Unit = callbacks.onDraftChange ?: { localDraft = it }
    val defaultId = state.providers.firstOrNull()?.id.orEmpty()
    val selectedId = draft.selectedProviderId.ifBlank { defaultId }

    TextButton(
        onClick = {
            if (!draft.expanded && draft.selectedProviderId.isBlank()) {
                updateDraft(
                    draft.copy(
                        expanded = true,
                        selectedProviderId = defaultId,
                        clientId = state.customClientIds[defaultId].orEmpty(),
                    ),
                )
            } else {
                updateDraft(draft.copy(expanded = !draft.expanded))
            }
        },
    ) {
        Text(stringResource(R.string.remotes_byo_toggle))
    }
    if (draft.expanded) {
        ByoKeysExpandedContent(
            state = state,
            draft = draft,
            selectedId = selectedId,
            onDraftChange = updateDraft,
            callbacks = callbacks,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ByoKeysExpandedContent(
    state: ByoKeysSectionState,
    draft: ByoKeysDraft,
    selectedId: String,
    onDraftChange: (ByoKeysDraft) -> Unit,
    callbacks: ByoKeysSectionCallbacks,
) {
    Column(verticalArrangement = Arrangement.spacedBy(VirgaSpacing.sm)) {
        Text(
            stringResource(R.string.remotes_byo_explainer),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(VirgaSpacing.sm)) {
            state.providers.forEach { provider ->
                FilterChip(
                    selected = provider.id == selectedId,
                    onClick = {
                        onDraftChange(
                            draft.copy(
                                selectedProviderId = provider.id,
                                clientId = state.customClientIds[provider.id].orEmpty(),
                                clientKey = "",
                            ),
                        )
                    },
                    label = { Text(provider.displayName) },
                )
            }
        }
        ByoKeysFields(
            selectedId = selectedId,
            draft = draft,
            onDraftChange = onDraftChange,
        )
        ByoKeysActionRow(
            state = state,
            selectedId = selectedId,
            draft = draft,
            onDraftChange = onDraftChange,
            callbacks = callbacks,
        )
    }
}

@Composable
private fun ByoKeysFields(
    selectedId: String,
    draft: ByoKeysDraft,
    onDraftChange: (ByoKeysDraft) -> Unit,
) {
    OutlinedTextField(
        value = draft.clientId,
        onValueChange = { onDraftChange(draft.copy(clientId = it)) },
        label = { Text(stringResource(R.string.remotes_byo_client_id)) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.None,
            autoCorrectEnabled = false,
        ),
        modifier = Modifier.fillMaxWidth(),
    )
    if (selectedId == OAuthProviders.GoogleDrive.id) {
        OutlinedTextField(
            value = draft.clientKey,
            onValueChange = { onDraftChange(draft.copy(clientKey = it)) },
            label = { Text(stringResource(R.string.remotes_byo_client_secret)) },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.None,
                autoCorrectEnabled = false,
            ),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun ByoKeysActionRow(
    state: ByoKeysSectionState,
    selectedId: String,
    draft: ByoKeysDraft,
    onDraftChange: (ByoKeysDraft) -> Unit,
    callbacks: ByoKeysSectionCallbacks,
) {
    val showKeyField = selectedId == OAuthProviders.GoogleDrive.id
    val hasStoredId = selectedId in state.customClientIds
    Row(horizontalArrangement = Arrangement.spacedBy(VirgaSpacing.sm)) {
        TextButton(
            onClick = {
                callbacks.onSaveClientId(selectedId, draft.clientId)
                // Only forward a non-blank key: a blank field means "leave the stored
                // secret alone" (setClientSecret treats blank as removal).
                if (showKeyField && draft.clientKey.isNotBlank()) {
                    callbacks.onSaveClientSecret(selectedId, draft.clientKey)
                    onDraftChange(draft.copy(clientKey = ""))
                }
            },
            enabled = selectedId.isNotBlank(),
        ) { Text(stringResource(R.string.remotes_byo_save)) }
        if (hasStoredId) {
            TextButton(
                onClick = {
                    callbacks.onClearClientId(selectedId)
                    if (showKeyField) callbacks.onClearClientSecret(selectedId)
                    onDraftChange(draft.copy(clientId = "", clientKey = ""))
                },
            ) { Text(stringResource(R.string.remotes_byo_clear)) }
        }
    }
}
