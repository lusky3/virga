package app.lusk.virga.feature.sync

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource

/** Asks whether to sync now although a task's Wi-Fi-only or charging-only setting is not met. */
@Composable
internal fun SyncConfirmDialog(
    pending: PendingSync?,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (pending == null) return
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.sync_confirm_title)) },
        text = { Text(stringResource(confirmMessageRes(pending))) },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(stringResource(R.string.sync_confirm_action)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.sync_confirm_cancel)) }
        },
    )
}
