package app.lusk.virga.feature.sync

import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import java.io.File

/**
 * Returns true when this device supports and holds all-files access
 * (`MANAGE_EXTERNAL_STORAGE`, Android 11 / API 30+).
 *
 * On Android 8 to 10 (API 26 to 29) this always returns false even if the legacy
 * `READ_EXTERNAL_STORAGE` runtime permission is granted: the app targets API 36
 * without `requestLegacyExternalStorage` (so Android 10 enforces scoped storage)
 * and does not declare `WRITE_EXTERNAL_STORAGE` (so downloads cannot write to raw
 * filesystem paths on Android 8 to 9). Those releases use SAF (`content://`) URIs
 * staged by `LocalStaging` instead.
 */
internal fun hasAllFilesAccess(): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && Environment.isExternalStorageManager()

/**
 * Resolves a folder picked via SAF `OpenDocumentTree` to the source path to store:
 * - With all-files access on API 30+, converts [uri] to a real filesystem path via
 *   [resolveTreeUriToPath] (returns null if the volume cannot be mapped or does not exist).
 * - Otherwise (API 26 to 29, or API 30+ without all-files access such as the Play build),
 *   stores the `content://` [uri] string directly for SAF staging.
 */
internal fun resolvePickedTreeUri(uri: Uri): String? =
    if (hasAllFilesAccess()) resolveTreeUriToPath(uri) else uri.toString()

/**
 * Best-effort resolution of a SAF tree [uri] to a real filesystem path, for the
 * all-files-access (FOSS) build where rclone can read the path directly. Returns
 * null when the volume can't be mapped or the resolved path doesn't exist.
 *
 * Shared by [SyncTaskEditScreen] and the first-sync wizard — kept in its own file
 * so the dependency is explicit rather than relying on package-private co-location.
 *
 * Rejects path traversal: a malicious DocumentsProvider could return a document id
 * with ".." segments, so the canonical result must stay within the storage root.
 */
internal fun resolveTreeUriToPath(uri: Uri): String? {
    val docId = DocumentsContract.getTreeDocumentId(uri) ?: return null
    val colonIdx = docId.indexOf(':')
    if (colonIdx < 0) return null
    val volume = docId.substring(0, colonIdx)
    val relativePath = docId.substring(colonIdx + 1)
    val base = if (volume.equals("primary", ignoreCase = true)) {
        Environment.getExternalStorageDirectory().absolutePath
    } else {
        "/storage/$volume"
    }
    val resolved = if (relativePath.isEmpty()) File(base) else File(base, relativePath)
    val canonical = runCatching { resolved.canonicalPath }.getOrNull() ?: return null
    val canonicalBase = runCatching { File(base).canonicalPath }.getOrNull() ?: return null
    if (canonical != canonicalBase && !canonical.startsWith("$canonicalBase/")) return null
    return if (resolved.exists()) canonical else null
}
