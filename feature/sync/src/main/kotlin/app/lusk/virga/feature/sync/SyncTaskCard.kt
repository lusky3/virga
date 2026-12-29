package app.lusk.virga.feature.sync

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.lusk.virga.core.common.model.SyncProgress
import app.lusk.virga.core.common.model.SyncStatus
import app.lusk.virga.core.common.util.formatFileSize
import app.lusk.virga.core.common.model.SyncRun
import app.lusk.virga.core.common.model.SyncTask
import app.lusk.virga.core.designsystem.component.VirgaCard
import app.lusk.virga.core.designsystem.component.VirgaCardState
import app.lusk.virga.core.designsystem.theme.LocalVirgaColors
import app.lusk.virga.core.designsystem.theme.VirgaSpacing
import app.lusk.virga.core.designsystem.theme.rememberReduceMotion

@Composable
internal fun SyncTaskCard(
    task: SyncTask,
    latestRun: SyncRun?,
    selected: Boolean,
    inSelectionMode: Boolean,
    liveProgress: SyncProgress? = null,
    waiting: Boolean = false,
    retrying: Boolean = false,
    onSyncNow: () -> Unit,
    onCancelSync: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onDuplicate: () -> Unit,
    onEdit: () -> Unit,
    onOpenHistory: () -> Unit,
    onDelete: () -> Unit,
) {
    val isActiveRun = waiting || retrying || latestRun?.status == SyncStatus.RUNNING ||
        latestRun?.status == SyncStatus.QUEUED
    var overflowExpanded by remember { mutableStateOf(false) }
    val cardState = when {
        isActiveRun -> VirgaCardState.Active
        selected -> VirgaCardState.Selected
        else -> VirgaCardState.Default
    }
    val openCd = stringResource(R.string.sync_task_open_cd)
    val switchCd = stringResource(R.string.sync_task_cd_enabled_switch, task.name)

    VirgaCard(
        state = cardState,
        onClick = onClick,
        onLongClick = onLongClick,
        contentPadding = PaddingValues(start = VirgaSpacing.sm, end = VirgaSpacing.xs, top = VirgaSpacing.md, bottom = VirgaSpacing.md),
        modifier = Modifier.semantics {
            // The row click toggles selection in selection mode, so only label it "Open task" outside it.
            if (!inSelectionMode) onClick(label = openCd, action = null)
        },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (inSelectionMode) {
                Checkbox(checked = selected, onCheckedChange = { onClick() })
                Spacer(Modifier.width(VirgaSpacing.xs))
            }
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = task.name,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (latestRun != null) {
                        Spacer(Modifier.width(VirgaSpacing.sm))
                        SyncStatusBadge(status = latestRun.status)
                    }
                }
                Text(
                    text = stringResource(
                        R.string.sync_task_path_summary,
                        task.sourcePath,
                        task.remoteName,
                        task.remotePath,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = stringResource(
                        R.string.sync_task_schedule_summary,
                        stringResource(directionLabelRes(task.direction)),
                        app.lusk.virga.sync.SyncSchedule.describe(
                            task.scheduleDaysMask, task.scheduleHour, task.scheduleMinute,
                        ) ?: task.intervalMinutes?.let { "every ${it}m" } ?: "manual",
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (liveProgress != null) {
                    LiveProgressLine(progress = liveProgress)
                } else if (waiting || retrying) {
                    Text(
                        text = stringResource(
                            if (retrying) R.string.sync_task_retrying_note else R.string.sync_task_waiting_note,
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else if (latestRun != null) {
                    LastRunLine(run = latestRun)
                }
            }
            Switch(
                checked = task.enabled,
                onCheckedChange = onToggleEnabled,
                modifier = Modifier.semantics {
                    contentDescription = switchCd
                },
            )
            if (isActiveRun) {
                IconButton(onClick = onCancelSync) {
                    Icon(
                        Icons.Filled.Cancel,
                        contentDescription = stringResource(R.string.sync_task_cd_cancel),
                    )
                }
            } else {
                IconButton(onClick = onSyncNow) {
                    Icon(
                        Icons.Filled.PlayArrow,
                        contentDescription = stringResource(R.string.sync_task_cd_sync_now),
                    )
                }
            }
            IconButton(onClick = { overflowExpanded = true }) {
                Icon(
                    Icons.Filled.MoreVert,
                    contentDescription = stringResource(R.string.sync_task_cd_more),
                )
            }
            DropdownMenu(
                expanded = overflowExpanded,
                onDismissRequest = { overflowExpanded = false },
            ) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.sync_task_menu_run)) },
                    onClick = { onSyncNow(); overflowExpanded = false },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.sync_task_menu_duplicate)) },
                    onClick = { onDuplicate(); overflowExpanded = false },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.sync_task_menu_edit)) },
                    onClick = { onEdit(); overflowExpanded = false },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.sync_task_menu_history)) },
                    onClick = { onOpenHistory(); overflowExpanded = false },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.sync_task_menu_delete)) },
                    onClick = { onDelete(); overflowExpanded = false },
                )
            }
        }
    }
}

/**
 * Live transfer treatment for an active run (BRAND §10/§12): the wavy
 * "precipitation" progress bar tinted `running` (indeterminate while still
 * listing) plus a compact metrics line. Under reduce-motion it degrades to a
 * static determinate bar (BRAND §12).
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun LiveProgressLine(progress: SyncProgress) {
    val running = LocalVirgaColors.current.running
    val reduceMotion = rememberReduceMotion()
    Spacer(Modifier.height(VirgaSpacing.xs))
    when {
        reduceMotion && progress.totalBytes > 0 ->
            LinearProgressIndicator(progress = { progress.fraction }, color = running, modifier = Modifier.fillMaxWidth())
        reduceMotion ->
            LinearProgressIndicator(color = running, modifier = Modifier.fillMaxWidth())
        progress.totalBytes > 0 ->
            LinearWavyProgressIndicator(progress = { progress.fraction }, color = running, modifier = Modifier.fillMaxWidth())
        else ->
            LinearWavyProgressIndicator(color = running, modifier = Modifier.fillMaxWidth())
    }
    Spacer(Modifier.height(VirgaSpacing.xs))
    val parts = buildList {
        if (progress.totalBytes > 0) add("${(progress.fraction * 100).toInt()}%")
        if (progress.totalFiles > 0) add("${progress.transferredFiles}/${progress.totalFiles} files")
        if (progress.speedBytesPerSec > 0) add("${formatFileSize(progress.speedBytesPerSec.toLong())}/s")
        progress.etaSeconds?.let { add("ETA ${formatEta(it)}") }
    }
    Text(
        text = if (parts.isEmpty()) stringResource(R.string.sync_summary_starting) else parts.joinToString(" · "),
        style = MaterialTheme.typography.labelSmall,
        color = running,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

private fun formatEta(seconds: Long): String = when {
    seconds >= 3600 -> "${seconds / 3600}h ${(seconds % 3600) / 60}m"
    seconds >= 60 -> "${seconds / 60}m"
    else -> "${seconds}s"
}

@Composable
private fun LastRunLine(run: SyncRun) {
    val relTime = remember(run.startedAtEpochMs) {
        DateUtils.getRelativeTimeSpanString(
            run.startedAtEpochMs,
            System.currentTimeMillis(),
            DateUtils.MINUTE_IN_MILLIS,
        ).toString()
    }
    val sizeLabel = if (run.bytesTransferred > 0) " · ${formatFileSize(run.bytesTransferred)}" else ""
    val line = pluralStringResource(
        R.plurals.sync_task_last_run_line,
        run.filesTransferred,
        relTime,
        run.filesTransferred,
    ) + sizeLabel
    Text(
        text = line,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}
