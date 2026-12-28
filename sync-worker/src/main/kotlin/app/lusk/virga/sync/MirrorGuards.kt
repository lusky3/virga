package app.lusk.virga.sync

import android.os.Build
import android.os.Environment
import app.lusk.virga.core.common.error.VirgaError
import app.lusk.virga.core.common.model.SyncDirection
import app.lusk.virga.core.common.model.SyncTask
import app.lusk.virga.core.rclone.RcloneEngine
import app.lusk.virga.core.rclone.SourceFilter
import kotlinx.coroutines.CancellationException
import java.io.File

/** Deletion limit applied to a mirror when the task sets none. */
internal const val DEFAULT_MAX_DELETE = 100

/** True when this device supports and holds all-files access (Android 11+ only). */
internal fun hasAllFilesAccess(): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && Environment.isExternalStorageManager()

/** The deletion limit a mirror of [task] runs with: an explicit MaxDelete in the extra
 *  config wins, then the task's own limit, then [DEFAULT_MAX_DELETE]. */
internal fun effectiveMaxDelete(task: SyncTask): Int =
    (ExtraConfigParser.parseToMap(task.extraConfig)["MaxDelete"] as? Number)?.toInt()
        ?: task.maxDelete
        ?: DEFAULT_MAX_DELETE

/** rclone's own marker for the deletion-limit stop (core/stats `lastError`). */
private const val MAX_DELETE_MARKER = "max-delete"

/** Whether the error text is the "too many deletions" stop. Other failed deletions
 *  (permission, network, sign-in) are not, even though rclone words the job error alike. */
internal fun isMaxDeleteStop(message: String?): Boolean =
    message != null && message.contains(MAX_DELETE_MARKER, ignoreCase = true)

/** Message for a mirror stopped by its deletion limit. rclone deletes up to the limit
 *  before it stops (checked with 1.74.2), so this must not promise nothing was deleted. */
internal fun maxDeleteStopMessage(limit: Int): String =
    "The mirror stopped because it reached its limit of $limit deleted files. Files up to " +
        "that limit may already have been deleted. If the deletions are expected, raise " +
        "\"Max deletes before abort\" in this task's Advanced settings and sync again."

internal const val NO_ALL_FILES_ACCESS_MESSAGE =
    "This folder needs all-files access, which isn't granted, so the sync was stopped before " +
        "changing or deleting anything. Grant all-files access in Settings, or pick the folder again."

internal const val NO_READ_STORAGE_MESSAGE =
    "This folder needs the storage permission, which isn't granted, so the sync was stopped before " +
        "changing or deleting anything. Allow Virga to read storage in Settings, or pick the folder again."

internal const val CHOOSE_FOLDER_AGAIN_MESSAGE =
    "On Android 8 to 10 Virga can only change files in a folder you choose through the folder picker, " +
        "so this sync was stopped before changing or deleting anything. Open the task, choose the " +
        "folder again and sync again."

/**
 * Access a mirror or move of a real (non content://) folder needs, or null when it has it.
 * Android 11+ needs all-files access. Android 8 to 10 has no such setting: an upload mirror
 * only reads the folder, so the storage read permission is enough; a move or a download
 * mirror must write there, which Virga can't, so the user has to choose the folder again.
 */
internal fun realPathAccessProblem(
    sdkInt: Int,
    allFilesAccess: Boolean,
    readStorage: Boolean,
    direction: SyncDirection,
    move: Boolean,
): String? = when {
    sdkInt >= Build.VERSION_CODES.R -> NO_ALL_FILES_ACCESS_MESSAGE.takeUnless { allFilesAccess }
    move || direction == SyncDirection.DOWNLOAD -> CHOOSE_FOLDER_AGAIN_MESSAGE
    else -> NO_READ_STORAGE_MESSAGE.takeUnless { readStorage }
}

private const val CHECK_FAILED_MESSAGE =
    "Couldn't check the source folder, so the mirror was stopped before deleting anything. " +
        "Check the connection and the folder, then try again."

/** The task's filter, built the way the sync itself builds it. */
internal fun SyncTask.sourceFilter(): SourceFilter = SourceFilter(
    rules = filters.lines().filter { it.isNotBlank() },
    minSize = minSize.ifBlank { null },
    maxSize = maxSize.ifBlank { null },
    minAge = minAge.ifBlank { null },
    maxAge = maxAge.ifBlank { null },
)

/**
 * Checked before a mirror deletes anything: returns a user-facing failure message when
 * the source has no file the task would sync, or can't be read; null when it is safe to
 * go on. rclone treats an empty source as valid and would empty the destination. Asks
 * rclone, with the task's own filters, so excluded files and empty folders don't count.
 * [localPath] is the folder rclone reads for an upload (the staged copy for a content://
 * source). Network and sign-in errors keep their type; any other failure to check stops
 * the mirror.
 */
internal suspend fun mirrorSourceProblem(
    engine: RcloneEngine,
    task: SyncTask,
    localPath: String,
): String? {
    val upload = when (task.direction) {
        SyncDirection.UPLOAD -> true
        SyncDirection.DOWNLOAD -> false
        SyncDirection.BISYNC -> return null
    }
    if (upload && !isReadableDir(localPath)) {
        return "Can't read the source folder, so the mirror was stopped before deleting anything. " +
            "Check that the folder still exists and that Virga can access it."
    }
    // The same root the sync reads (its srcFs), so anchored filter rules match the same paths.
    val root = if (upload) localPath else "${task.remoteName}:${task.remotePath.removePrefix("/")}"
    return when (sourceHasFiles(engine, task, root)) {
        null -> CHECK_FAILED_MESSAGE
        true -> null
        false -> emptySourceMessage(upload)
    }
}

private fun emptySourceMessage(upload: Boolean): String = if (upload) {
    "The source folder has no files to sync (it is empty, or every file is excluded by " +
        "this task's filters), so the mirror was stopped before deleting anything. If you want " +
        "the destination emptied, delete its files yourself or turn Mirror off."
} else {
    "The cloud folder has no files to sync (it is empty, or every file is excluded by " +
        "this task's filters), so the mirror was stopped before deleting anything on this " +
        "device. If you want this device's folder emptied, delete its files yourself or turn Mirror off."
}

/** True/false from rclone, or null when the check itself couldn't be completed. Network and
 *  sign-in errors are rethrown with their type so retry and sign-in prompts still apply. */
@Suppress("TooGenericExceptionCaught")
private suspend fun sourceHasFiles(engine: RcloneEngine, task: SyncTask, root: String): Boolean? =
    try {
        engine.hasFiles(root, "", task.sourceFilter())
    } catch (e: CancellationException) {
        throw e
    } catch (e: VirgaError.Network) {
        throw e
    } catch (e: VirgaError.Auth) {
        throw e
    } catch (e: VirgaError.Rclone) {
        // rclone reports a remote's own sign-in or timeout errors this way.
        val text = e.message.orEmpty()
        throw if (isSignInError(text)) VirgaError.Auth(task.remoteName, text, e) else e
    } catch (_: Exception) {
        null
    }

private fun isReadableDir(path: String): Boolean = File(path).let { it.isDirectory && it.listFiles() != null }
