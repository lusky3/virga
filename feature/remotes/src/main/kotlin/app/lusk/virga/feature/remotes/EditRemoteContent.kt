package app.lusk.virga.feature.remotes

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import app.lusk.virga.core.common.model.RemoteOption
import app.lusk.virga.core.designsystem.theme.VirgaSpacing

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
    val editValues = remember(state.editDraft.values, updateEdit) {
        DraftMutableMap(state.editDraft.values) { transform ->
            updateEdit { it.copy(values = transform(it.values)) }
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
