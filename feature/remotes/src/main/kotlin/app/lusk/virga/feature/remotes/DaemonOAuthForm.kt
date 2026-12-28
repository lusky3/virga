package app.lusk.virga.feature.remotes

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import app.lusk.virga.core.designsystem.theme.VirgaSpacing

/** State inputs for [DaemonOAuthForm]. */
internal data class DaemonOAuthFormState(
    val providerName: String,
    /** UI-M2: gates the Connect button — a blank remote name would dead-end the flow. */
    val nameUsable: Boolean,
    val oauthInProgress: Boolean,
    val tokenPrompt: String?,
    val fieldPrompt: DaemonOAuthFieldPrompt? = null,
    val draft: DaemonOAuthDraft = DaemonOAuthDraft(),
)

/** Callbacks for [DaemonOAuthForm]. */
internal data class DaemonOAuthFormCallbacks(
    /** When non-null, draft mutations are hoisted to [RemotesViewModel] memory. */
    val onDraftChange: ((DaemonOAuthDraft) -> Unit)? = null,
    val onConnect: (clientId: String, clientSecret: String) -> Unit,
    val onSubmitToken: (token: String) -> Unit,
    val onSubmitFieldAnswer: (answer: String) -> Unit = {},
    val onCancel: () -> Unit,
    /** Secondary action: restart with paste-token (forcePasteToken=true) as a fallback. */
    val onUseDesktopAuth: (clientId: String, clientSecret: String) -> Unit = { _, _ -> },
)

/**
 * Form shown when signing in through rclone's daemon OAuth flow (for non-bundled
 * OAuth providers like Box, and for Google Drive / OneDrive / Dropbox when no
 * built-in or saved client ID is configured).
 *
 * All credentials, pasted tokens, and field answers stay in ViewModel memory (via
 * [DaemonOAuthDraft]) or plain `remember` — never in `rememberSaveable` / saved
 * instance state.
 */
@Composable
internal fun DaemonOAuthForm(
    state: DaemonOAuthFormState,
    callbacks: DaemonOAuthFormCallbacks,
    modifier: Modifier = Modifier,
) {
    var localDraft by remember { mutableStateOf(state.draft) }
    val draft = if (callbacks.onDraftChange != null) state.draft else localDraft
    val updateDraft: (DaemonOAuthDraft) -> Unit = callbacks.onDraftChange ?: { localDraft = it }

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(VirgaSpacing.sm)) {
        Text(
            text = stringResource(R.string.remotes_daemon_oauth_title, state.providerName),
            style = MaterialTheme.typography.titleMedium,
        )
        Text(
            text = stringResource(R.string.remotes_daemon_oauth_subtitle),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        DaemonOAuthCredentialFields(
            draft = draft,
            enabled = !state.oauthInProgress,
            onDraftChange = updateDraft,
        )
        DaemonOAuthStageContent(
            state = state,
            draft = draft,
            onDraftChange = updateDraft,
            callbacks = callbacks,
        )
    }
}

@Composable
private fun DaemonOAuthCredentialFields(
    draft: DaemonOAuthDraft,
    enabled: Boolean,
    onDraftChange: (DaemonOAuthDraft) -> Unit,
) {
    OutlinedTextField(
        value = draft.clientId,
        onValueChange = { onDraftChange(draft.copy(clientId = it)) },
        label = { Text(stringResource(R.string.remotes_daemon_oauth_client_id)) },
        singleLine = true,
        enabled = enabled,
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.None,
            autoCorrectEnabled = false,
        ),
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = draft.clientKey,
        onValueChange = { onDraftChange(draft.copy(clientKey = it)) },
        label = { Text(stringResource(R.string.remotes_daemon_oauth_client_secret)) },
        singleLine = true,
        enabled = enabled,
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.None,
            autoCorrectEnabled = false,
        ),
        modifier = Modifier.fillMaxWidth(),
        visualTransformation = PasswordVisualTransformation(),
    )
}

@Composable
private fun DaemonOAuthStageContent(
    state: DaemonOAuthFormState,
    draft: DaemonOAuthDraft,
    onDraftChange: (DaemonOAuthDraft) -> Unit,
    callbacks: DaemonOAuthFormCallbacks,
) {
    when {
        state.fieldPrompt != null -> DaemonOAuthFieldInput(
            prompt = state.fieldPrompt,
            value = draft.fieldAnswer,
            onValueChange = { onDraftChange(draft.copy(fieldAnswer = it)) },
            onSubmit = { answer ->
                callbacks.onSubmitFieldAnswer(answer)
                onDraftChange(draft.copy(fieldAnswer = ""))
            },
            onCancel = {
                onDraftChange(draft.copy(fieldAnswer = ""))
                callbacks.onCancel()
            },
        )
        state.tokenPrompt != null -> DaemonOAuthPasteStage(
            instructions = state.tokenPrompt,
            token = draft.token,
            onTokenChange = { onDraftChange(draft.copy(token = it)) },
            onSubmit = { pasted ->
                callbacks.onSubmitToken(pasted.trim())
                onDraftChange(draft.copy(token = ""))
            },
            onCancel = {
                onDraftChange(draft.copy(token = ""))
                callbacks.onCancel()
            },
        )
        state.oauthInProgress -> DaemonOAuthWaitingRow(onCancel = callbacks.onCancel)
        else -> DaemonOAuthConnectButtons(
            nameUsable = state.nameUsable,
            onConnect = { callbacks.onConnect(draft.clientId, draft.clientKey) },
            onUseDesktopAuth = { callbacks.onUseDesktopAuth(draft.clientId, draft.clientKey) },
        )
    }
}

@Composable
private fun DaemonOAuthPasteStage(
    instructions: String,
    token: String,
    onTokenChange: (String) -> Unit,
    onSubmit: (String) -> Unit,
    onCancel: () -> Unit,
) {
    Text(
        text = instructions,
        style = MaterialTheme.typography.bodySmall,
        fontFamily = FontFamily.Monospace,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    OutlinedTextField(
        value = token,
        onValueChange = onTokenChange,
        label = { Text(stringResource(R.string.remotes_daemon_oauth_paste_label)) },
        minLines = 2,
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.None,
            autoCorrectEnabled = false,
        ),
        modifier = Modifier.fillMaxWidth(),
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(VirgaSpacing.sm, Alignment.End),
    ) {
        TextButton(onClick = onCancel) {
            Text(stringResource(R.string.remotes_daemon_oauth_cancel))
        }
        Button(
            onClick = { onSubmit(token) },
            enabled = token.isNotBlank(),
        ) {
            Text(stringResource(R.string.remotes_daemon_oauth_paste_submit))
        }
    }
}

@Composable
private fun DaemonOAuthWaitingRow(onCancel: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(VirgaSpacing.sm),
    ) {
        CircularProgressIndicator(modifier = Modifier.size(24.dp))
        Text(
            stringResource(R.string.remotes_daemon_oauth_waiting),
            style = MaterialTheme.typography.bodyMedium,
        )
        Spacer(Modifier.weight(1f))
        TextButton(onClick = onCancel) { Text(stringResource(R.string.remotes_daemon_oauth_cancel)) }
    }
}

@Composable
private fun DaemonOAuthConnectButtons(
    nameUsable: Boolean,
    onConnect: () -> Unit,
    onUseDesktopAuth: () -> Unit,
) {
    Button(
        onClick = onConnect,
        enabled = nameUsable,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(stringResource(R.string.remotes_daemon_oauth_connect))
    }
    TextButton(
        onClick = onUseDesktopAuth,
        enabled = nameUsable,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(stringResource(R.string.remotes_daemon_oauth_use_desktop))
    }
}

/**
 * Input section shown when rclone requires a field value with no usable default.
 * Extracted to keep [DaemonOAuthForm]'s composable body under the Lizard nloc limit.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DaemonOAuthFieldInput(
    prompt: DaemonOAuthFieldPrompt,
    value: String,
    onValueChange: (String) -> Unit,
    onSubmit: (String) -> Unit,
    onCancel: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(VirgaSpacing.sm)) {
        Text(
            text = prompt.help.ifBlank { prompt.label },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            label = { Text(prompt.label) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.None,
                autoCorrectEnabled = false,
            ),
            visualTransformation =
                if (prompt.isPassword) PasswordVisualTransformation() else VisualTransformation.None,
            modifier = Modifier.fillMaxWidth(),
        )
        if (prompt.examples.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(VirgaSpacing.sm)) {
                prompt.examples.forEach { example ->
                    AssistChip(
                        onClick = { onValueChange(example) },
                        label = { Text(example) },
                    )
                }
            }
        }
        DaemonOAuthFieldActions(
            canSubmit = value.isNotBlank(),
            onSubmit = { onSubmit(value) },
            onCancel = onCancel,
        )
    }
}

@Composable
private fun DaemonOAuthFieldActions(
    canSubmit: Boolean,
    onSubmit: () -> Unit,
    onCancel: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(VirgaSpacing.sm, Alignment.End),
    ) {
        TextButton(onClick = onCancel) {
            Text(stringResource(R.string.remotes_daemon_oauth_cancel))
        }
        Button(onClick = onSubmit, enabled = canSubmit) {
            Text(stringResource(R.string.remotes_daemon_oauth_field_submit))
        }
    }
}
