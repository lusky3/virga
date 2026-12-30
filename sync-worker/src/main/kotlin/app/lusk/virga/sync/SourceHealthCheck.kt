package app.lusk.virga.sync

import android.content.Context
import android.net.Uri
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import app.lusk.virga.core.common.dispatchers.DispatcherProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.io.InputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Advisory pre-sync probe: sample-reads a few files from a SAF tree under a tight,
 * generous timeout. A timeout on a sample read is a strong "the card is failing" signal,
 * so the worker can fail fast with an actionable message instead of starting a doomed,
 * minutes-long run. Generous on purpose (few files, multi-second budget) to avoid false
 * positives on a merely-slow card.
 */
@Singleton
class SourceHealthCheck @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dispatchers: DispatcherProvider,
) {
    enum class HealthResult { OK, TIMED_OUT, UNREADABLE }

    suspend fun probe(
        treeUri: String,
        sampleSize: Int = 3,
        perReadTimeoutMs: Long = 5_000L,
    ): HealthResult {
        if (!treeUri.startsWith("content://")) return HealthResult.OK
        val tree = DocumentFile.fromTreeUri(context, treeUri.toUri())
            ?: return HealthResult.UNREADABLE
        if (!tree.canRead()) return HealthResult.UNREADABLE
        val files = firstFiles(tree, sampleSize)
        for (f in files) {
            when (readProbe(f.uri, perReadTimeoutMs)) {
                HealthResult.TIMED_OUT -> return HealthResult.TIMED_OUT
                HealthResult.UNREADABLE -> return HealthResult.UNREADABLE
                HealthResult.OK -> Unit
            }
        }
        return HealthResult.OK
    }

    /** Depth-first first [limit] regular files in the tree. */
    private fun firstFiles(dir: DocumentFile, limit: Int): List<DocumentFile> {
        val out = mutableListOf<DocumentFile>()
        fun walk(d: DocumentFile) {
            for (child in d.listFiles()) {
                if (out.size >= limit) return
                if (child.isDirectory) walk(child) else out.add(child)
            }
        }
        walk(dir)
        return out
    }

    /** Reads a small head of one file under [timeoutMs]; closes the stream on timeout. */
    private suspend fun readProbe(uri: Uri, timeoutMs: Long): HealthResult {
        val stream: InputStream = openOrNull(uri) ?: return HealthResult.UNREADABLE
        return timedRead(stream, timeoutMs)
    }

    /** Opens the document stream, or null if it can't be opened (lost permission, IO). */
    private fun openOrNull(uri: Uri): InputStream? =
        try {
            context.contentResolver.openInputStream(uri)
        } catch (_: Exception) {
            null
        }

    /** Reads a small head of [stream] under [timeoutMs]; closes it on timeout so a wedged
     *  read where the provider honors close() is broken rather than blocking forever. */
    private suspend fun timedRead(stream: InputStream, timeoutMs: Long): HealthResult = coroutineScope {
        var readOk = false
        val job = launch(dispatchers.io) {
            try {
                stream.use { it.read(ByteArray(PROBE_READ_BYTES)) }
                readOk = true
            } catch (e: CancellationException) {
                throw e
            } catch (_: IOException) {
                readOk = false
            }
        }
        val done = withTimeoutOrNull(timeoutMs) { job.join() }
        when {
            done == null -> {
                runCatching { stream.close() }
                job.cancel()
                HealthResult.TIMED_OUT
            }
            readOk -> HealthResult.OK
            // A read that failed (IO error) without timing out — an unreadable sample.
            else -> HealthResult.UNREADABLE
        }
    }

    /** Test-only seam: run the timeout/close mechanic against a supplied stream. */
    internal suspend fun timedReadForTest(stream: InputStream, timeoutMs: Long): HealthResult =
        timedRead(stream, timeoutMs)

    private companion object {
        /** Bytes read from each sampled file — just enough to force a real read. */
        const val PROBE_READ_BYTES = 64 * 1024
    }
}

/** Actionable message for a failed preflight, or null when healthy. */
internal fun preflightFailureMessage(result: SourceHealthCheck.HealthResult): String? =
    when (result) {
        SourceHealthCheck.HealthResult.TIMED_OUT ->
            "Your source card or drive didn't respond — it may be failing. Copy your files " +
                "off and replace it."
        SourceHealthCheck.HealthResult.UNREADABLE ->
            "Can't read the selected folder — re-select it for this task."
        SourceHealthCheck.HealthResult.OK -> null
    }
