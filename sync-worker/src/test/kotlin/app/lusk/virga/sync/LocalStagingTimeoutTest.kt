package app.lusk.virga.sync

import android.content.Context
import app.lusk.virga.core.common.dispatchers.DispatcherProvider
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LocalStagingTimeoutTest {

    private lateinit var context: Context
    private lateinit var staging: LocalStaging

    private val realDispatchers = object : DispatcherProvider {
        override val main = Dispatchers.Unconfined
        override val default = Dispatchers.IO
        override val io = Dispatchers.IO
    }

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        staging = LocalStaging(context, realDispatchers)
    }

    /** An InputStream whose read() blocks until close() is called from another thread. */
    private class BlockingStream(val closed: AtomicBoolean) : InputStream() {
        override fun read(): Int {
            while (!closed.get()) Thread.sleep(10)
            return -1
        }
        override fun close() { closed.set(true) }
    }

    /** An InputStream whose reads always fail (a bad-sector source). */
    private class ErroringStream : InputStream() {
        override fun read(): Int = throw java.io.IOException("bad sector")
        override fun read(b: ByteArray, off: Int, len: Int): Int = throw java.io.IOException("bad sector")
    }

    @Test
    fun `a read that exceeds the timeout is closed, counted TIMEOUT, and leaves no partial file`() = runBlocking {
        val closed = AtomicBoolean(false)
        // Drive the helper directly via the test-only entry point.
        val dest = File(context.cacheDir, "out.bin")
        val outcome = staging.copyDocumentToFileTimedForTest(
            stream = BlockingStream(closed),
            dest = dest,
            timeoutMs = 50L,
        )
        assertThat(outcome).isEqualTo(LocalStaging.CopyOutcome.TIMEOUT)
        // The watcher closes the wedged stream from another thread, shortly after returning.
        val deadline = System.currentTimeMillis() + 2_000
        while (!closed.get() && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertThat(closed.get()).isTrue()
        assertThat(dest.exists()).isFalse() // partial output removed so it can't be uploaded
    }

    @Test
    fun `a stream that errors mid-copy is counted ERROR and leaves no partial file`() = runBlocking {
        val dest = File(context.cacheDir, "errored.bin")
        // The IO error is captured by the child as ERROR — it must NOT escape and abort
        // the whole staging copy.
        val outcome = staging.copyDocumentToFileTimedForTest(
            stream = ErroringStream(),
            dest = dest,
            timeoutMs = 5_000L,
        )
        assertThat(outcome).isEqualTo(LocalStaging.CopyOutcome.ERROR)
        assertThat(dest.exists()).isFalse()
    }

    @Test
    fun `a normal stream copies fully and is counted as COPIED`() = runBlocking {
        val dest = File(context.cacheDir, "copied.bin")
        val outcome = staging.copyDocumentToFileTimedForTest(
            stream = "hello".byteInputStream(),
            dest = dest,
            timeoutMs = 5_000L,
        )
        assertThat(outcome).isEqualTo(LocalStaging.CopyOutcome.COPIED)
        assertThat(dest.readText()).isEqualTo("hello")
    }

    /** A read that blocks forever and ignores close(), released only at the end of the test. */
    private class UnstoppableStream(val release: java.util.concurrent.CountDownLatch) : InputStream() {
        override fun read(): Int {
            while (true) {
                try { release.await(); return -1 } catch (_: InterruptedException) { /* ignore */ }
            }
        }
        override fun read(b: ByteArray, off: Int, len: Int): Int = read()
        override fun close() { /* ignored */ }
    }

    /** Serves [chunks] chunks of 1 KiB, sleeping [delayMs] before each. */
    private class SlowStream(var chunks: Int, val delayMs: Long) : InputStream() {
        override fun read(): Int = throw UnsupportedOperationException()
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (chunks == 0) return -1
            Thread.sleep(delayMs)
            chunks--
            java.util.Arrays.fill(b, off, off + 1024, 7)
            return 1024
        }
    }

    @Test
    fun `a read that never returns and ignores close does not hang the copy`() = runBlocking {
        val release = java.util.concurrent.CountDownLatch(1)
        val dest = File(context.cacheDir, "wedged.bin")
        try {
            val outcome = kotlinx.coroutines.withTimeout(5_000) {
                staging.copyDocumentToFileTimedForTest(UnstoppableStream(release), dest, 100L)
            }
            assertThat(outcome).isEqualTo(LocalStaging.CopyOutcome.TIMEOUT)
        } finally {
            release.countDown()
        }
        Thread.sleep(200)
        assertThat(dest.exists()).isFalse()
    }

    @Test
    fun `a slow file that keeps making progress is copied even if it outlasts the timeout`() = runBlocking {
        val dest = File(context.cacheDir, "slow.bin")
        // 12 chunks x 50 ms = ~600 ms in total, against a 200 ms no-progress limit.
        val outcome = staging.copyDocumentToFileTimedForTest(SlowStream(12, 50L), dest, 200L)
        assertThat(outcome).isEqualTo(LocalStaging.CopyOutcome.COPIED)
        assertThat(dest.length()).isEqualTo(12L * 1024)
    }

    @Test
    fun `CopyTally records the failed file with its path`() {
        val tally = LocalStaging.CopyTally()
        tally.record(LocalStaging.CopyOutcome.ERROR, "DCIM/a.jpg")
        tally.record(LocalStaging.CopyOutcome.TIMEOUT, "DCIM/b.mov")
        assertThat(tally.failures.map { it.path }).containsExactly("DCIM/a.jpg", "DCIM/b.mov").inOrder()
        assertThat(tally.errors).isEqualTo(2)
    }

    @Test
    fun `cleanupRun removes only that run's stage dirs`() = runBlocking {
        val root = File(context.cacheDir, "saf-stage")
        val mine = File(root, "abc-12").apply { mkdirs() }
        val other = File(root, "abc-112").apply { mkdirs() }
        staging.cleanupRun(12)
        assertThat(mine.exists()).isFalse()
        assertThat(other.exists()).isTrue()
    }

    @Test
    fun `sweepStale removes old stage dirs but not ones from this process or in use`() = runBlocking {
        val root = File(context.cacheDir, "saf-stage")
        val old = File(root, "old-1").apply { mkdirs(); setLastModified(1_000L) }
        val fresh = File(root, "fresh-2").apply { mkdirs() }
        val removed = staging.sweepStale(processStartMs = System.currentTimeMillis() - 60_000)
        assertThat(removed).isEqualTo(1)
        assertThat(old.exists()).isFalse()
        assertThat(fresh.exists()).isTrue() // modified after the cutoff: a run of this process
    }

    @Test
    fun `CopyTally record folds outcomes into copied, error, and timeout totals`() {
        val tally = LocalStaging.CopyTally()
        tally.record(LocalStaging.CopyOutcome.COPIED)
        tally.record(LocalStaging.CopyOutcome.COPIED)
        tally.record(LocalStaging.CopyOutcome.ERROR)
        tally.record(LocalStaging.CopyOutcome.TIMEOUT)
        assertThat(tally.copied).isEqualTo(2)
        // A timeout counts as both a timeout AND an error (file is absent from the stage).
        assertThat(tally.errors).isEqualTo(2)
        assertThat(tally.timeouts).isEqualTo(1)
    }

    /** An InputStream whose reads throw a runtime error, as a provider does when access is withdrawn. */
    private class WithdrawnAccessStream : InputStream() {
        override fun read(): Int = throw SecurityException("permission revoked")
        override fun read(b: ByteArray, off: Int, len: Int): Int = throw SecurityException("permission revoked")
    }

    @Test
    fun `a SecurityException while reading is a failed file, not a crash`() = runBlocking {
        val dest = File(context.cacheDir, "revoked.bin")
        // Before the fix this escaped the detached copy coroutine and killed the process.
        val outcome = staging.copyDocumentToFileTimedForTest(WithdrawnAccessStream(), dest, 5_000L)
        assertThat(outcome).isEqualTo(LocalStaging.CopyOutcome.ERROR)
        assertThat(dest.exists()).isFalse()
    }

    @Test
    fun `a copy abandoned mid-file leaves no stage dir behind once its run has cleaned up`() = runBlocking {
        val release = java.util.concurrent.CountDownLatch(1)
        // A stage dir the run no longer tracks (its cleanup already ran).
        val stageDir = File(context.cacheDir, "saf-stage/abc-1").apply { mkdirs() }
        val dest = File(stageDir, "wedged.bin")
        val outcome = kotlinx.coroutines.withTimeout(5_000) {
            staging.copyDocumentToFileTimedForTest(UnstoppableStream(release), dest, 100L, stageDir)
        }
        assertThat(outcome).isEqualTo(LocalStaging.CopyOutcome.TIMEOUT)
        // The wedged read finally returns after the abandon; the thread must tidy up the stage dir.
        release.countDown()
        val deadline = System.currentTimeMillis() + 2_000
        while (stageDir.exists() && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertThat(stageDir.exists()).isFalse()
    }
}
