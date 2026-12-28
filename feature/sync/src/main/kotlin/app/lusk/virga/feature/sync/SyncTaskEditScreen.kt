package app.lusk.virga.feature.sync

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import app.lusk.virga.core.designsystem.component.ToggleRow
import app.lusk.virga.core.designsystem.theme.VirgaSpacing
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.lusk.virga.core.common.model.SyncDirection
import java.io.File
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SyncTaskEditScreen(
    taskId: Long,
    prefillRemote: String? = null,
    prefillRemotePath: String? = null,
    onBack: () -> Unit,
    onNavigateToRemotes: () -> Unit = {},
    onBrowseDestination: (remoteName: String) -> Unit = {},
    viewModel: SyncTaskEditViewModel = hiltViewModel(),
) {
    LaunchedEffect(taskId) { viewModel.load(taskId, prefillRemote, prefillRemotePath) }
    val form by viewModel.form.collectAsStateWithLifecycle()
    val remotes by viewModel.availableRemotes.collectAsStateWithLifecycle()
    val showAdvanced by viewModel.showAdvanced.collectAsStateWithLifecycle()
    val advancedExpanded by viewModel.advancedExpanded.collectAsStateWithLifecycle()
    val scrollState = rememberScrollState()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()
    val unresolvedMsg = stringResource(R.string.sync_edit_source_path_unresolvable)

    val folderLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri: Uri? ->
        if (uri != null) {
            context.contentResolver.takePersistableUriPermission(
                uri,
                android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
            val path = resolvePickedTreeUri(uri)
            if (path != null) {
                viewModel.applySourcePath(path)
            } else {
                coroutineScope.launch { snackbarHostState.showSnackbar(unresolvedMsg) }
            }
        }
    }

    // With all-files access (foss build), use a real-path folder browser so the
    // user can pick the SD-card / storage root — paths SAF's OpenDocumentTree
    // blocks with a "privacy" restriction. Scoped-storage builds fall back to SAF.
    var showLocalPicker by remember { mutableStateOf(false) }
    if (showLocalPicker) {
        LocalFolderPickerDialog(
            onDismiss = { showLocalPicker = false },
            onSelect = { path -> viewModel.applySourcePath(path) },
        )
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        if (taskId > 0) stringResource(R.string.sync_edit_title_edit)
                        else stringResource(R.string.sync_edit_title_new),
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.sync_edit_cd_back),
                        )
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .padding(VirgaSpacing.md)
                .imePadding()
                .verticalScroll(scrollState),
            verticalArrangement = Arrangement.spacedBy(VirgaSpacing.md),
        ) {
            // Task name. Track focus-then-blur so the "required" error only appears
            // after real user interaction (onFocusChanged fires with isFocused=false
            // on initial composition, which must NOT mark the field touched).
            val nameWasFocused = remember { mutableStateOf(false) }
            OutlinedTextField(
                value = form.name,
                onValueChange = { viewModel.update { f -> f.copy(name = it) } },
                label = { Text(stringResource(R.string.sync_edit_field_name)) },
                singleLine = true,
                isError = form.nameError != null,
                supportingText = form.nameError?.let { msg ->
                    { Text(msg, modifier = Modifier.semantics { error(msg) }) }
                },
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.None,
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Next,
                ),
                trailingIcon = if (form.name.isNotEmpty()) {
                    { IconButton(onClick = { viewModel.update { f -> f.copy(name = "") } }) { Icon(Icons.Filled.Clear, stringResource(R.string.sync_edit_cd_clear_field)) } }
                } else null,
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged {
                        if (it.isFocused) nameWasFocused.value = true
                        else if (nameWasFocused.value) viewModel.touchName()
                    }
                    .semantics { form.nameError?.let { error(it) } },
            )

            // Source path
            SourcePathField(
                value = form.sourcePath,
                error = form.sourcePathError,
                onValueChange = { viewModel.update { f -> f.copy(sourcePath = it) } },
                onBlur = viewModel::touchSourcePath,
                onClear = viewModel::clearSourcePath,
                onChooseFolder = {
                    if (hasAllFilesAccess()) {
                        showLocalPicker = true
                    } else {
                        folderLauncher.launch(null)
                    }
                },
            )

            // Remote
            RemoteDropdown(
                remotes = remotes,
                selected = form.remoteName,
                error = form.remoteNameError,
                onSelect = { v -> viewModel.update { f -> f.copy(remoteName = v) }; viewModel.touchRemoteName() },
                onNavigateToRemotes = onNavigateToRemotes,
            )

            val remotePathWasFocused = remember { mutableStateOf(false) }
            OutlinedTextField(
                value = form.remotePath,
                onValueChange = { viewModel.update { f -> f.copy(remotePath = it) } },
                label = { Text(stringResource(R.string.sync_edit_field_remote_path)) },
                singleLine = true,
                isError = form.remotePathError != null,
                supportingText = form.remotePathError?.let { msg ->
                    { Text(msg, modifier = Modifier.semantics { error(msg) }) }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                trailingIcon = if (form.remotePath.isNotEmpty()) {
                    { IconButton(onClick = { viewModel.update { f -> f.copy(remotePath = "") } }) { Icon(Icons.Filled.Clear, stringResource(R.string.sync_edit_cd_clear_field)) } }
                } else null,
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged {
                        if (it.isFocused) remotePathWasFocused.value = true
                        else if (remotePathWasFocused.value) viewModel.touchRemotePath()
                    }
                    .semantics { form.remotePathError?.let { error(it) } },
            )
            // Browse the selected remote to pick a destination folder (needs a remote first).
            TextButton(
                onClick = { onBrowseDestination(form.remoteName) },
                enabled = form.remoteName.isNotBlank(),
                modifier = Modifier.padding(top = VirgaSpacing.xs),
            ) {
                Icon(Icons.Filled.FolderOpen, contentDescription = null)
                Text(
                    text = stringResource(
                        if (form.remoteName.isBlank()) R.string.sync_edit_browse_dest_needs_remote
                        else R.string.sync_edit_browse_dest,
                    ),
                    modifier = Modifier.padding(start = VirgaSpacing.sm),
                )
            }

            // Direction
            DirectionSegmentedRow(
                selected = form.direction,
                directionError = form.directionError,
                onSelect = { viewModel.update { f -> f.copy(direction = it) } },
            )

            IntervalDropdown(
                selected = form.intervalMinutes,
                customMinutes = form.customIntervalMinutes,
                customIntervalError = form.customIntervalError,
                isCalendar = form.isCalendarSchedule,
                onSelect = { viewModel.update { f -> f.copy(intervalMinutes = it) } },
                onCustomMinutes = { viewModel.update { f -> f.copy(customIntervalMinutes = it) } },
                onSelectCalendar = viewModel::selectCalendarSchedule,
            )

            if (form.isCalendarSchedule) {
                CalendarScheduleEditor(
                    days = form.scheduleDays,
                    hour = form.scheduleHour,
                    minute = form.scheduleMinute,
                    daysError = form.scheduleDaysError,
                    onToggleDay = viewModel::toggleScheduleDay,
                    onTimeChange = viewModel::setScheduleTime,
                    scheduleTimes = form.scheduleTimes,
                    onAddTime = viewModel::addScheduleTime,
                    onRemoveTime = viewModel::removeScheduleTime,
                )
            }

            // Wi-Fi only toggle
            ToggleRow(
                label = stringResource(R.string.sync_edit_field_wifi_only),
                checked = form.wifiOnly,
                onChange = { v -> viewModel.update { f -> f.copy(wifiOnly = v) } },
            )

            // Require charging toggle
            ToggleRow(
                label = stringResource(R.string.sync_edit_field_require_charging),
                checked = form.requiresCharging,
                onChange = { v -> viewModel.update { f -> f.copy(requiresCharging = v) } },
            )

            // Filters (Tier 1) — include/exclude rule builder.
            FilterEditor(
                filters = form.filters,
                onFiltersChange = { v -> viewModel.update { f -> f.copy(filters = v) } },
            )

            // Size / age filters (B5) — rclone MinSize/MaxSize/MinAge/MaxAge.
            SizeAgeFilterEditor(
                state = SizeAgeFilterState(
                    minSize = form.minSize,
                    maxSize = form.maxSize,
                    minAge = form.minAge,
                    maxAge = form.maxAge,
                    minSizeError = form.minSizeError,
                    maxSizeError = form.maxSizeError,
                    minAgeError = form.minAgeError,
                    maxAgeError = form.maxAgeError,
                ),
                onChange = { field, v ->
                    viewModel.update { f ->
                        when (field) {
                            SizeAgeFilterField.MIN_SIZE -> f.copy(minSize = v)
                            SizeAgeFilterField.MAX_SIZE -> f.copy(maxSize = v)
                            SizeAgeFilterField.MIN_AGE -> f.copy(minAge = v)
                            SizeAgeFilterField.MAX_AGE -> f.copy(maxAge = v)
                        }
                    }
                },
            )

            // Performance preset (Tier 1) — maps to rclone transfers/checkers.
            PerformancePresetRow(form = form, viewModel = viewModel)

            // Mirror (Tier 1, destructive) — delete-extraneous, safety-railed.
            // Inert for a DOWNLOAD into a SAF (content://) folder: the write-back
            // into the picked tree is create/overwrite-only and never deletes local
            // entries, so Mirror can't be honored there. Disable it (and force it off)
            // rather than letting the user enable a toggle that silently does nothing.
            val mirrorInert = form.direction == SyncDirection.DOWNLOAD &&
                form.sourcePath.startsWith("content://")
            MirrorToggleRow(
                enabled = form.deleteExtraneous && !mirrorInert,
                inert = mirrorInert,
                onChange = { v -> viewModel.update { f -> f.copy(deleteExtraneous = v) } },
            )

            // Move mode (0.3.0, destructive) — delete-source after transfer.
            // Forbidden for SAF sources (content://) — staging never has access to
            // delete the originals — and for BISYNC (two-way sync manages its own
            // deletions). Mutually exclusive with Mirror (set in VM update logic).
            val moveInert = form.sourcePath.startsWith("content://") ||
                form.direction == SyncDirection.BISYNC
            MoveToggleRow(
                enabled = form.deleteSource && !moveInert,
                inert = moveInert,
                onChange = { v -> viewModel.update { f -> f.copy(deleteSource = v) } },
            )

            // Advanced section (Tier 2/3) — hidden unless the user opts in (WS2.0),
            // or revealed when an advanced field has a validation error blocking save.
            // Keep visible while expanded so fixing the last error does not hide the field mid-edit.
            if (showAdvanced || advancedExpanded || form.hasAdvancedError) {
                AdvancedSection(
                    form = form,
                    viewModel = viewModel,
                    expanded = advancedExpanded,
                    onToggleExpanded = viewModel::toggleAdvanced,
                )
            }

            SaveTaskSection(
                form = form,
                onSave = {
                    viewModel.save(onBack)
                    val current = viewModel.form.value
                    if (!current.isValid && current.basicErrors.isNotEmpty()) {
                        coroutineScope.launch { scrollState.animateScrollTo(0) }
                    }
                },
            )
        }
    }
}

@Composable
private fun SaveTaskSection(
    form: SyncTaskForm,
    onSave: () -> Unit,
) {
    if (form.submitAttempted && !form.isValid) {
        form.firstValidationError?.let { firstError ->
            val summary = stringResource(R.string.sync_edit_validation_summary, firstError)
            Text(
                text = summary,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.semantics { error(summary) },
            )
        }
    }
    Button(
        onClick = onSave,
        modifier = Modifier.fillMaxWidth(),
    ) { Text(stringResource(R.string.sync_edit_save)) }
}

@Composable
private fun SourcePathField(
    value: String,
    error: String?,
    onValueChange: (String) -> Unit,
    onBlur: () -> Unit,
    onClear: () -> Unit,
    onChooseFolder: () -> Unit,
) {
    val wasFocused = remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(VirgaSpacing.xs)) {
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            label = { Text(stringResource(R.string.sync_edit_field_source_path)) },
            placeholder = { Text(stringResource(R.string.sync_edit_field_source_placeholder)) },
            singleLine = true,
            isError = error != null,
            supportingText = error?.let { msg ->
                { Text(msg, modifier = Modifier.semantics { error(msg) }) }
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
            trailingIcon = if (value.isNotEmpty()) {
                { IconButton(onClick = onClear) { Icon(Icons.Filled.Clear, stringResource(R.string.sync_edit_cd_clear_field)) } }
            } else null,
            modifier = Modifier
                .fillMaxWidth()
                .onFocusChanged {
                    if (it.isFocused) wasFocused.value = true
                    else if (wasFocused.value) onBlur()
                }
                .semantics { error?.let { error(it) } },
        )
        Row(horizontalArrangement = Arrangement.spacedBy(VirgaSpacing.sm)) {
            TextButton(onClick = onChooseFolder) {
                Icon(Icons.Filled.FolderOpen, contentDescription = null, modifier = Modifier.padding(end = VirgaSpacing.xs))
                Text(stringResource(R.string.sync_edit_source_choose_folder))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RemoteDropdown(
    remotes: List<String>,
    selected: String,
    error: String?,
    onSelect: (String) -> Unit,
    onNavigateToRemotes: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }) {
        OutlinedTextField(
            value = selected.ifBlank { stringResource(R.string.sync_edit_field_remote_placeholder) },
            onValueChange = {},
            readOnly = true,
            label = { Text(stringResource(R.string.sync_edit_field_remote)) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            isError = error != null,
            supportingText = error?.let { msg ->
                { Text(msg, modifier = Modifier.semantics { error(msg) }) }
            },
            modifier = Modifier
                .fillMaxWidth()
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                .semantics { error?.let { error(it) } },
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            if (remotes.isEmpty()) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.sync_edit_no_remotes_item)) },
                    onClick = { expanded = false; onNavigateToRemotes() },
                )
            }
            remotes.forEach { name ->
                DropdownMenuItem(
                    text = { Text(name) },
                    onClick = { onSelect(name); expanded = false },
                )
            }
        }
    }
}

// MirrorToggleRow lives in SyncTaskEditMirror.kt (extracted to keep this file < 500 lines).

@Composable
private fun DirectionSegmentedRow(
    selected: SyncDirection,
    directionError: String?,
    onSelect: (SyncDirection) -> Unit,
) {
    val entries = SyncDirection.entries
    Column(verticalArrangement = Arrangement.spacedBy(VirgaSpacing.xs)) {
        Text(stringResource(R.string.sync_edit_field_direction), style = MaterialTheme.typography.labelLarge)
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            entries.forEachIndexed { index, dir ->
                SegmentedButton(
                    selected = selected == dir,
                    onClick = { onSelect(dir) },
                    shape = SegmentedButtonDefaults.itemShape(index = index, count = entries.size),
                    label = { Text(stringResource(directionLabelRes(dir))) },
                )
            }
        }
        Text(
            text = stringResource(directionHintRes(selected)),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (directionError != null) {
            Text(
                text = directionError,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.semantics { error(directionError) },
            )
        }
    }
}

internal fun directionLabelRes(dir: SyncDirection): Int = when (dir) {
    SyncDirection.UPLOAD -> R.string.sync_direction_upload
    SyncDirection.DOWNLOAD -> R.string.sync_direction_download
    SyncDirection.BISYNC -> R.string.sync_direction_bisync
}

private fun directionHintRes(dir: SyncDirection): Int = when (dir) {
    SyncDirection.UPLOAD -> R.string.sync_direction_hint_upload
    SyncDirection.DOWNLOAD -> R.string.sync_direction_hint_download
    SyncDirection.BISYNC -> R.string.sync_direction_hint_bisync
}


