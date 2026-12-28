package app.lusk.virga.feature.explorer

import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState

/**
 * Accessibility semantics for a file browser row.
 *
 * In selection mode every row, folders included, is a checkbox that reports whether it is
 * selected, and activating it toggles the selection (the row's own click handler does that).
 * Outside selection mode a folder gets an "Open folder" action label. The label's action is
 * `null` so it only renames the row's real click handler instead of replacing it.
 */
internal fun Modifier.fileRowSemantics(
    description: String,
    isDir: Boolean,
    selectionMode: Boolean,
    isSelected: Boolean,
    openFolderLabel: String,
): Modifier = semantics(mergeDescendants = true) {
    contentDescription = description
    when {
        selectionMode -> {
            role = Role.Checkbox
            toggleableState = if (isSelected) ToggleableState.On else ToggleableState.Off
        }
        isDir -> {
            role = Role.Button
            onClick(label = openFolderLabel, action = null)
        }
    }
}
