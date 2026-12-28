package app.lusk.virga.sync

import android.os.Build
import android.os.Environment
import app.lusk.virga.core.common.error.VirgaError
import app.lusk.virga.core.common.model.SyncDirection
import app.lusk.virga.core.common.model.SyncTask
import app.lusk.virga.core.rclone.RcloneEngine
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

private val MAX_DELETE_STOP = Regex("failed to delete \\d+ files?|max-delete", RegexOption.IGNORE_CASE)

/** Whether rclone's error text is the "too many deletions" stop. */
internal fun isMaxDeleteStop(message: String?): Boolean =
    message != null && MAX_DELETE_STOP.containsMatchIn(message)

/** Message for a mirror stopped by its deletion limit. rclone deletes up to the limit
 *  before it stops (checked with 1.74.2), so this must not promise nothing was deleted. */
internal fun maxDeleteStopMessage(limit: Int): String =
    "The mirror stopped because it reached its limit of $limit deleted files. Files up to " +
        "that limit may already have been deleted. If the deletions are expected, raise " +
        "\"Max deletes before abort\" in this task's Advanced settings and sync again."

internal const val NO_ALL_FILES_ACCESS_MESSAGE =
    "This folder needs all-files access, which isn't granted, so the sync was stopped before " +
        "changing or deleting anything. Grant all-files access in Settings, or pick the folder again."

/**
 * Checked before a mirror deletes anything: returns a user-facing failure message when
 * the source is empty or can't be read, null when it is safe to go on. rclone treats an
 * empty source as valid and would empty the destination. [localPath] is the folder
 * rclone reads for an upload (the staged copy for a content:// source).
 */
internal suspend fun mirrorSourceProblem(
    engine: RcloneEngine,
    task: SyncTask,
    localPath: String,
): String? = when (task.direction) {
    SyncDirection.UPLOAD -> localSourceProblem(localPath)
    SyncDirection.DOWNLOAD -> cloudSourceProblem(engine, task)
    SyncDirection.BISYNC -> null
}

private fun localSourceProblem(path: String): String? {
    val root = File(path)
    if (!root.isDirectory || root.listFiles() == null) {
        return "Can't read the source folder, so the mirror was stopped before deleting anything. " +
            "Check that the folder still exists and that Virga can access it."
    }
    return if (containsFile(root)) {
        null
    } else {
        "The source folder is empty, so the mirror was stopped before deleting anything. " +
            "If you want the destination emptied, delete its files yourself or turn Mirror off."
    }
}

private fun containsFile(dir: File): Boolean =
    dir.listFiles().orEmpty().any { it.isFile || (it.isDirectory && containsFile(it)) }

@Suppress("TooGenericExceptionCaught")
private suspend fun cloudSourceProblem(engine: RcloneEngine, task: SyncTask): String? {
    val entries = try {
        engine.listDir(remote = "${task.remoteName}:", path = task.remotePath.removePrefix("/"))
    } catch (e: CancellationException) {
        throw e
    } catch (e: VirgaError.Network) {
        throw e
    } catch (e: VirgaError.Auth) {
        throw e
    } catch (_: Exception) {
        return "Couldn't read the cloud folder, so the mirror was stopped before deleting anything " +
            "on this device. Check the connection and the folder, then try again."
    }
    return if (entries.isEmpty()) {
        "The cloud folder is empty, so the mirror was stopped before deleting anything on this " +
            "device. If you want this device's folder emptied, delete its files yourself or turn Mirror off."
    } else {
        null
    }
}
