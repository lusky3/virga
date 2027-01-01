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

    private fun dirFor(path1: String, path2: String): File {
        val digest = MessageDigest.getInstance("SHA-256").digest("$path1\u0000$path2".toByteArray())
        return File(baseDir, digest.take(HASH_BYTES).joinToString("") { "%02x".format(it) })
    }

    /**
     * The rclone `workdir` to use for [path1] and [path2]. Listings from an earlier version
     * are adopted first, so every caller (a real run and a preview alike) sees them.
     */
    fun workDir(path1: String, path2: String): File {
        val dir = dirFor(path1, path2)
        if (!hasListings(dir)) adoptLegacy(path1, path2, dir)
        return dir
    }

    /** True when both listings from a finished run exist for this pair. */
    fun exists(path1: String, path2: String): Boolean = hasListings(workDir(path1, path2))

    /**
     * Forget the listings of every pair whose cloud side is the remote [name]. Called when
     * the remote is deleted so a new account given the same name cannot inherit the old
     * account's baseline, which would read its missing files as deletions.
     */
    fun forgetRemote(name: String) {
        baseDir.listFiles()?.forEach { dir ->
            val pair = File(dir, PAIR_FILE).takeIf { it.isFile }?.readText()?.lines()?.getOrNull(1)
            if (pair != null && pair.startsWith("$name:")) dir.deleteRecursively()
        }
        legacyDir.listFiles { f -> f.name.contains("..${safe("$name:")}") }?.forEach { it.delete() }
    }

    /** Record which pair a directory belongs to, for [forgetRemote]. */
    fun remember(path1: String, path2: String) {
        val dir = dirFor(path1, path2)
        if (dir.isDirectory || dir.mkdirs()) {
            runCatching { File(dir, PAIR_FILE).writeText("$path1\n$path2\n") }
        }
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
        private const val PAIR_FILE = "pair.txt"
        const val SUFFIX_1 = ".path1.lst"
        const val SUFFIX_2 = ".path2.lst"
        private val UNSAFE = Regex("""[\s\\/:?*]""")

        /** rclone's bisync session name, which prefixes the listing file names. */
        fun sessionName(path1: String, path2: String): String = "${safe(path1)}..${safe(path2)}"

        // rclone drops trailing slashes before it builds the name, and one leading slash.
        private fun safe(path: String): String = UNSAFE.replace(path.trimEnd('/').removePrefix("/"), "_")
    }
}
