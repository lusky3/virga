package app.lusk.virga.sync

import android.content.Context
import android.net.Uri
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import app.lusk.virga.core.common.dispatchers.DispatcherProvider
import app.lusk.virga.core.common.model.SyncDirection
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import javax.inject.Inject
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Singleton

/**
 * Bridges the SAF (Storage Access Framework) tree URI world with rclone's
 * requirement for a real filesystem path.
 *
 * When [prepare] receives a `content://` source:
 * - UPLOAD: copies the SAF tree into a private cache dir so rclone can read it.
 * - DOWNLOAD: creates an empty cache dir; rclone writes there, then
 *   [writeBack] copies results into the SAF tree.
 *
 * A plain filesystem path passes through unchanged ([StagedSource.isStaged] = false).
 *
 * Bisync with a SAF source is rejected upstream (SyncWorker + SyncTaskEditViewModel)
 * and will never reach here under normal operation.
 */
@Singleton
class LocalStaging @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dispatchers: DispatcherProvider,
) {

    enum class CopyOutcome { COPIED, ERROR, TIMEOUT }

    /** A source file that did not make it into the stage, and why. [path] is relative to the picked folder. */
    data class StageFailure(val path: String, val reason: String)

    private companion object {
        /** A staged file read is abandoned after this long WITHOUT progress (no byte read or
         *  written). It is not a limit on the whole file, so a big file on slow but working
         *  storage still copies. */
        const val STALL_TIMEOUT_MS = 30_000L

        /** After this many wedged reads the card is treated as failing and the remaining
         *  files are not attempted (each wedged read holds a thread that may never return). */
        const val MAX_WEDGED_READS = 3

        const val COPY_BUFFER_BYTES = 64 * 1024
        const val STAGE_ROOT = "saf-stage"
        const val MAX_RECORDED_FAILURES = 100
    }

    /** Stage dirs of runs in this process, so the startup sweep can never touch them. */
    private val activeStages = ConcurrentHashMap.newKeySet<String>()

    /** Copy coroutines are NOT children of the caller: a read that never returns can't be
     *  cancelled, and as a child it would hold the whole run hostage. */
    private val copyScope = CoroutineScope(
        SupervisorJob() + CoroutineExceptionHandler { _, _ -> /* run() records its own failures */ },
    )

    data class StagedSource(
        val localPath: String,
        val isStaged: Boolean,
        val treeUriString: String? = null,
        val cacheDir: File? = null,
        /**
         * For a staged UPLOAD/BISYNC: whether the SAF tree was actually readable.
         * False means the persisted URI permission was lost — the worker MUST NOT
         * proceed (an empty staged dir mirror-synced upstream would delete the
         * cloud destination). Always true for DOWNLOAD / non-staged sources.
         */
        val sourceReadable: Boolean = true,
        /** Number of files copied into the staging dir (staged UPLOAD/BISYNC only). */
        val stagedFileCount: Int = 0,
        /**
         * For a staged UPLOAD/BISYNC: whether EVERY source file was copied into the
         * staging dir. False means at least one file couldn't be read (null stream,
         * IO error, or an unsafe provider-supplied name). A delete-enabled mirror
         * MUST NOT run against an incomplete stage — rclone would delete the missing
         * files' counterparts on the cloud destination. Always true for DOWNLOAD /
         * non-staged sources.
         */
        val fullyStaged: Boolean = true,
        /** Number of source files abandoned because a single read exceeded the per-file
         *  timeout (a strong "the card is failing" signal). Counted within [errors]-style
         *  accounting too: a timed-out file is NOT in the staged copy. */
        val readTimeouts: Int = 0,
        /** Files that couldn't be staged (capped list, for the run's failed-file record). */
        val stageFailures: List<StageFailure> = emptyList(),
        /** Total files that couldn't be staged (the list above is capped). */
        val stageErrorCount: Int = 0,
    ) {
        /** Every file failed and none was copied: nothing to upload. */
        val nothingStaged: Boolean get() = stagedFileCount == 0 && stageErrorCount > 0
    }

    /**
     * Prepare the local path rclone should operate on. [runId] suffixes the stage
     * dir so concurrent runs of the same task (or two tasks sharing a SAF source)
     * never collide — without it both keyed only on the source hash and the
     * leading deleteRecursively() would wipe each other's in-flight stage.
     */
    suspend fun prepare(sourcePath: String, direction: SyncDirection, runId: Long): StagedSource =
        withContext(Dispatchers.IO) {
            if (!sourcePath.startsWith("content://")) {
                return@withContext StagedSource(localPath = sourcePath, isStaged = false)
            }
            val hash = sourcePath.hashCode().toUInt().toString(16)
            val stageDir = File(context.cacheDir, "$STAGE_ROOT/$hash-$runId")
            activeStages.add(stageDir.absolutePath)
            stageDir.deleteRecursively()
            stageDir.mkdirs()

            if (direction == SyncDirection.UPLOAD || direction == SyncDirection.BISYNC) {
                val tree = DocumentFile.fromTreeUri(context, sourcePath.toUri())
                // canRead() reflects whether we still hold the persisted permission.
                // If the tree is gone/unreadable, signal it so the worker fails
                // rather than treating an empty stage as "source has no files".
                if (tree == null || !tree.canRead()) {
                    return@withContext StagedSource(
                        localPath = stageDir.absolutePath,
                        isStaged = true,
                        treeUriString = sourcePath,
                        cacheDir = stageDir,
                        sourceReadable = false,
                        stagedFileCount = 0,
                    )
                }
                val tally = CopyTally(stageDir = stageDir)
                copyTreeToLocal(tree, stageDir, tally, "")
                return@withContext StagedSource(
                    localPath = stageDir.absolutePath,
                    isStaged = true,
                    treeUriString = sourcePath,
                    cacheDir = stageDir,
                    sourceReadable = true,
                    stagedFileCount = tally.copied,
                    fullyStaged = tally.errors == 0,
                    readTimeouts = tally.timeouts,
                    stageFailures = tally.failures,
                    stageErrorCount = tally.errors,
                )
            }
            // DOWNLOAD: leave stageDir empty; rclone fills it, writeBack copies out.
            StagedSource(
                localPath = stageDir.absolutePath,
                isStaged = true,
                treeUriString = sourcePath,
                cacheDir = stageDir,
            )
        }

    /**
     * Copy rclone's output (in [staged.cacheDir]) back into the SAF tree.
     * Only meaningful for staged downloads. Conservative: creates/overwrites files
     * only — does not delete SAF entries absent from the cache.
     */
    suspend fun writeBack(staged: StagedSource): Unit = withContext(Dispatchers.IO) {
        val cacheDir = staged.cacheDir ?: return@withContext
        val treeUri = staged.treeUriString ?: return@withContext
        val tree = DocumentFile.fromTreeUri(context, treeUri.toUri())
            ?: throw IOException("Can't open the destination folder — re-select it for this task.")
        val tally = CopyTally()
        copyLocalToTree(cacheDir, tree, tally)
        // Fail loudly: silently dropping downloaded files would record a clean sync
        // while the user's folder is missing data (the cache dir is about to be wiped).
        if (tally.errors > 0) {
            throw IOException("Couldn't write ${tally.errors} downloaded file(s) to the folder.")
        }
    }

    /** Delete the staging cache dir. Errors are silently ignored. */
    suspend fun cleanup(staged: StagedSource): Unit = withContext(Dispatchers.IO) {
        staged.cacheDir?.let { activeStages.remove(it.absolutePath) }
        runCatching { staged.cacheDir?.deleteRecursively() }
    }

    /** Delete every stage dir belonging to [runId]. Used when [prepare] was cancelled or
     *  crashed before the caller got a [StagedSource] back to clean up. */
    suspend fun cleanupRun(runId: Long): Unit = withContext(Dispatchers.IO) {
        File(context.cacheDir, STAGE_ROOT).listFiles().orEmpty()
            .filter { it.name.endsWith("-$runId") }
            .forEach {
                activeStages.remove(it.absolutePath)
                runCatching { it.deleteRecursively() }
            }
    }

    /**
     * Remove stage dirs left by earlier processes (a killed or crashed run). Leaves alone
     * any dir a run in this process has registered, and anything modified at or after
     * [processStartMs], so a run that starts while this sweep is running is never touched.
     * Returns how many dirs were removed.
     */
    suspend fun sweepStale(processStartMs: Long): Int = withContext(Dispatchers.IO) {
        File(context.cacheDir, STAGE_ROOT).listFiles().orEmpty()
            .filter { it.absolutePath !in activeStages && it.lastModified() < processStartMs }
            .count { runCatching { it.deleteRecursively() }.getOrDefault(false) }
    }

    // --- private helpers ---

    /** Running totals for a staging copy: files written vs. files that failed/skipped. */
    internal class CopyTally(
        var copied: Int = 0,
        var errors: Int = 0,
        var timeouts: Int = 0,
        val stageDir: File? = null,
    ) {
        val failures = mutableListOf<StageFailure>()

        /** Fold one file's [CopyOutcome] into the totals. A timeout counts as BOTH a
         *  timeout (the failing-card signal) and an error (the file isn't in the stage,
         *  so a mirror must not delete its remote counterpart). [path] names the file in
         *  the failed-file list. */
        fun record(outcome: CopyOutcome, path: String = "") {
            when (outcome) {
                CopyOutcome.COPIED -> copied++
                CopyOutcome.TIMEOUT -> { timeouts++; fail(path, "read stalled, file skipped") }
                CopyOutcome.ERROR -> fail(path, "couldn't be read, file skipped")
            }
        }

        fun fail(path: String, reason: String) {
            errors++
            if (failures.size < MAX_RECORDED_FAILURES) failures.add(StageFailure(path, reason))
        }
    }

    /**
     * Copies [dir] into [dest] recursively, accumulating into [tally]. Any file that
     * can't be staged — an unsafe provider name, a null input stream, or an IO error —
     * is counted as an error rather than silently dropped, so the caller can refuse to
     * run a delete-enabled mirror against an incomplete stage.
     */
    private suspend fun copyTreeToLocal(dir: DocumentFile, dest: File, tally: CopyTally, rel: String) {
        for (child in dir.listFiles()) {
            currentCoroutineContext().ensureActive()
            val path = rel + (child.name ?: "?")
            val target = safeChild(dest, child.name)
            if (target == null) {
                // A name we can't safely stage still corresponds to a real source file;
                // count it so a mirror upload doesn't delete its remote counterpart.
                tally.fail(path, "unsafe file name, file skipped")
                continue
            }
            if (child.isDirectory) {
                target.mkdirs()
                copyTreeToLocal(child, target, tally, "$path/")
            } else if (tally.timeouts >= MAX_WEDGED_READS) {
                tally.fail(path, "not attempted: the source storage stopped responding")
            } else {
                tally.record(copyDocumentToFileTimed(child.uri, target, tally.stageDir), path)
            }
        }
    }

    /** Copies one SAF document to [dest]; the read is abandoned after [STALL_TIMEOUT_MS]
     *  without progress. Open/IO failures give [CopyOutcome.ERROR]. */
    private suspend fun copyDocumentToFileTimed(uri: Uri, dest: File, stageDir: File?): CopyOutcome {
        val stream = try {
            context.contentResolver.openInputStream(uri) ?: return CopyOutcome.ERROR
        } catch (_: Exception) {
            return CopyOutcome.ERROR
        }
        return copyStreamTimed(stream, dest, STALL_TIMEOUT_MS, stageDir)
    }

    /**
     * Copy [stream] to [dest]. [stallMs] bounds the time WITHOUT progress, not the whole
     * copy. The blocking copy runs in [copyScope], detached from the caller: when a read
     * stalls we return TIMEOUT right away even if the read ignores close() and never comes
     * back (the thread is abandoned; it stops and deletes its partial file if it ever
     * wakes). A TIMEOUT/ERROR never leaves a partial file in the stage, otherwise an
     * additive upload could ship a truncated file.
     */
    private suspend fun copyStreamTimed(
        stream: InputStream,
        dest: File,
        stallMs: Long,
        stageDir: File? = null,
    ): CopyOutcome {
        val progress = StagedCopy(stream, dest) { removeStageIfFinished(stageDir) }
        val copy = copyScope.launch(dispatchers.io) { progress.run() }
        val poll = minOf(250L, maxOf(10L, stallMs / 4))
        try {
            while (copy.isActive) {
                kotlinx.coroutines.withTimeoutOrNull(poll) { copy.join() }
                if (copy.isActive && progress.idleMs() > stallMs) {
                    abandon(progress)
                    return CopyOutcome.TIMEOUT
                }
            }
        } catch (e: CancellationException) {
            abandon(progress)
            throw e
        }
        if (progress.copied) return CopyOutcome.COPIED
        runCatching { dest.delete() }
        return CopyOutcome.ERROR
    }

    /** State shared between the copy thread and the watcher, plus the copy loop itself. */
    private class StagedCopy(val stream: InputStream, val dest: File, val onAbandoned: () -> Unit) {
        @Volatile var lastProgressNs: Long = System.nanoTime()
        @Volatile var abandoned = false
        @Volatile var copied = false
        fun tick() { lastProgressNs = System.nanoTime() }
        fun idleMs(): Long = (System.nanoTime() - lastProgressNs) / 1_000_000L

        fun run() {
            try {
                stream.use { input ->
                    if (!abandoned) dest.outputStream().use { output ->
                        val buf = ByteArray(COPY_BUFFER_BYTES)
                        while (!abandoned) {
                            val n = input.read(buf)
                            if (n < 0) {
                                copied = !abandoned
                                break
                            }
                            output.write(buf, 0, n)
                            tick()
                        }
                    }
                }
            } catch (_: Exception) {
                // IOException, or a SecurityException when access is withdrawn mid-run: either
                // way this one file failed. Never let it escape and take the app down.
                copied = false
            }
            // Woke up after being abandoned: the file is no longer wanted, and the run may
            // already have swept the stage dir, so tidy up whatever this thread left behind.
            if (abandoned) {
                runCatching { dest.delete() }
                onAbandoned()
            }
        }
    }

    /** Give up on a wedged read: close its stream (on another thread, as close may block
     *  too) and delete the partial file. */
    private fun abandon(progress: StagedCopy) {
        progress.abandoned = true
        copyScope.launch(dispatchers.io) { runCatching { progress.stream.close() } }
        runCatching { progress.dest.delete() }
    }

    /** Removes [stageDir] when its run has already cleaned up (so it is no longer active):
     *  a copy abandoned mid-file can recreate files in it after that cleanup ran. */
    private fun removeStageIfFinished(stageDir: File?) {
        if (stageDir != null && stageDir.absolutePath !in activeStages) {
            runCatching { stageDir.deleteRecursively() }
        }
    }

    /** Test-only entry point: run the timeout/close logic against a supplied stream. */
    internal suspend fun copyDocumentToFileTimedForTest(
        stream: InputStream,
        dest: File,
        timeoutMs: Long,
        stageDir: File? = null,
    ): CopyOutcome = copyStreamTimed(stream, dest, timeoutMs, stageDir)

    private suspend fun copyLocalToTree(src: File, treeDir: DocumentFile, tally: CopyTally) {
        val children = src.listFiles() ?: return
        // Snapshot the tree's existing entries once. DocumentFile.findFile is an
        // O(n) provider query per call, so calling it per child would be O(n^2)
        // round-trips for a wide directory.
        val existing = treeDir.listFiles().mapNotNull { doc -> doc.name?.let { it to doc } }.toMap()
        for (child in children) {
            currentCoroutineContext().ensureActive()
            if (child.isDirectory) {
                val subDoc = existing[child.name]?.takeIf { it.isDirectory }
                    ?: treeDir.createDirectory(child.name)
                if (subDoc == null) { tally.errors++; continue }
                copyLocalToTree(child, subDoc, tally)
            } else {
                val mime = context.contentResolver.getType(Uri.fromFile(child)) ?: "application/octet-stream"
                val docFile = existing[child.name] ?: treeDir.createFile(mime, child.name)
                if (docFile == null) { tally.errors++; continue }
                val ok = runCatching {
                    val out = context.contentResolver.openOutputStream(docFile.uri, "wt") ?: return@runCatching false
                    out.use { output -> child.inputStream().use { input -> input.copyTo(output) } }
                    true
                }.getOrDefault(false)
                if (ok) tally.copied++ else tally.errors++
            }
        }
    }
}

/**
 * Resolve [name] as a direct child of [dest], rejecting provider-supplied
 * names that could escape the staging dir — null/empty, path separators,
 * '.'/'..', or any name whose canonical path lands outside [dest]. A
 * malicious or buggy DocumentsProvider can return arbitrary display names,
 * so this is the boundary that keeps staged copies app-private.
 */
internal fun safeChild(dest: File, name: String?): File? {
    if (name.isNullOrEmpty() || name == "." || name == ".." ||
        name.contains('/') || name.contains('\\')
    ) {
        return null
    }
    val child = File(dest, name)
    val destPrefix = dest.canonicalPath + File.separator
    return if (child.canonicalPath.startsWith(destPrefix)) child else null
}
