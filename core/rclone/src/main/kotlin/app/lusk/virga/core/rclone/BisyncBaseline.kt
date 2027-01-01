package app.lusk.virga.core.rclone

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Where rclone bisync keeps its listings, and whether a pair of paths has a usable baseline.
 *
 * The baseline of a two-way task is the pair of listings rclone wrote after its last good
 * run. They are the only thing that says what both sides looked like, so "does this task
 * have a baseline" is answered from those files and from nothing else. Run history is a
 * display log that the user can clear and that is pruned, so it must never decide this.
 *
 * Each (path1, path2) pair gets its own work directory under `filesDir/bisync`. `filesDir`
 * is not cleared by Android's "clear cache" or by the system's low-storage cleanup (only
 * "clear storage" removes it, and that removes the database too). A different folder or
 * account gives a different directory, so it reads as "no baseline" instead of reusing the
 * listings of another pair.
 *
 * Before this class existed, rclone wrote listings to its default cache location, which
 * is `$HOME/.cache/rclone/bisync` and so `filesDir/.cache/rclone/bisync`. The first time a
 * pair is asked about, listings found there are moved into the pair's directory so an
 * update keeps the baseline. If rclone's file naming cannot be matched, the result is a
 * rebuild in the safe resync mode, never a lost file.
 */
@Singleton
class BisyncBaseline internal constructor(
    private val baseDir: File,
    private val legacyDir: File,
) {
    @Inject constructor(@ApplicationContext context: Context) : this(
        File(context.filesDir, "bisync"),
        File(context.filesDir, ".cache/rclone/bisync"),
    )

    /** The rclone `workdir` to use for [path1] and [path2]. */
    fun workDir(path1: String, path2: String): File {
        val digest = MessageDigest.getInstance("SHA-256").digest("$path1\u0000$path2".toByteArray())
        return File(baseDir, digest.take(HASH_BYTES).joinToString("") { "%02x".format(it) })
    }

    /** True when both listings from a finished run exist for this pair. */
    fun exists(path1: String, path2: String): Boolean {
        val dir = workDir(path1, path2)
        return hasListings(dir) || adoptLegacy(path1, path2, dir)
    }

    private fun hasListings(dir: File): Boolean {
        val names = dir.list() ?: return false
        return names.any { it.endsWith(SUFFIX_1) } && names.any { it.endsWith(SUFFIX_2) }
    }

    private fun adoptLegacy(path1: String, path2: String, dir: File): Boolean {
        val session = sessionName(path1, path2)
        val old1 = File(legacyDir, session + SUFFIX_1)
        val old2 = File(legacyDir, session + SUFFIX_2)
        if (!old1.isFile || !old2.isFile) return false
        return runCatching {
            dir.mkdirs()
            Files.move(old1.toPath(), File(dir, old1.name).toPath(), StandardCopyOption.REPLACE_EXISTING)
            Files.move(old2.toPath(), File(dir, old2.name).toPath(), StandardCopyOption.REPLACE_EXISTING)
        }.isSuccess
    }

    internal companion object {
        private const val HASH_BYTES = 8
        const val SUFFIX_1 = ".path1.lst"
        const val SUFFIX_2 = ".path2.lst"
        private val UNSAFE = Regex("""[\s\\/:?*]""")

        /** rclone's bisync session name, which prefixes the listing file names. */
        fun sessionName(path1: String, path2: String): String = "${safe(path1)}..${safe(path2)}"

        private fun safe(path: String): String = UNSAFE.replace(path.removePrefix("/"), "_")
    }
}
