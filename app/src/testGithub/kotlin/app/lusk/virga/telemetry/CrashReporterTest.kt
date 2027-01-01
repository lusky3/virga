package app.lusk.virga.telemetry

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import io.sentry.Sentry
import java.io.ByteArrayInputStream
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Starts the real [CrashReporter] against a local server that stands in for Sentry and
 * checks the whole request that leaves the app, not only the event. Uses a fake address
 * and EXAMPLE_* values only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CrashReporterTest {
    private lateinit var server: MockWebServer
    private lateinit var context: Context

    @Before
    fun setUp() {
        server = MockWebServer().apply {
            dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
                override fun dispatch(request: RecordedRequest) = MockResponse().setResponseCode(200).setBody("{}")
            }
            start()
        }
        context = ApplicationProvider.getApplicationContext()
    }

    @After
    fun tearDown() {
        Sentry.close()
        server.shutdown()
    }

    private fun fakeDsn() = "http://EXAMPLE_KEY@${server.hostName}:${server.port}/1"

    private fun crash() {
        Sentry.captureException(IllegalStateException("EXAMPLE_FAILURE token=EXAMPLE_T"))
        Sentry.flush(5_000)
    }

    private fun RecordedRequest.envelopeText(): String {
        val raw = body.readByteArray()
        return if (getHeader("Content-Encoding") == "gzip") {
            GZIPInputStream(ByteArrayInputStream(raw)).readBytes().toString(Charsets.UTF_8)
        } else {
            raw.toString(Charsets.UTF_8)
        }
    }

    @Test
    fun `when on, the request carries only version, Android version, message and stack trace`() {
        val reporter = CrashReporter(context, fakeDsn())
        reporter.setEnabled(true)
        crash()

        val request = server.takeRequest(10, TimeUnit.SECONDS)
        assertThat(request).isNotNull()
        assertThat(request!!.path).isEqualTo("/api/1/envelope/")
        val text = request.envelopeText()

        // Every item in the envelope is the crash event: no sessions, no attachments.
        val lines = text.split('\n').filter { it.isNotBlank() }
        val itemTypes = lines.drop(1).map { JSONObject(it) }.filter { it.has("type") }.map { it.getString("type") }
        assertThat(itemTypes).containsExactly("event")

        val event = JSONObject(lines.last { it.contains("\"exception\"") })
        val contexts = event.optJSONObject("contexts")
        val contextKeys = contexts?.keys()?.asSequence()?.toList().orEmpty()
        assertThat(contextKeys).containsNoneIn(listOf("device", "app", "culture", "trace", "gpu", "browser"))
        for (key in listOf("user", "breadcrumbs", "tags", "extra", "request", "server_name", "dist", "modules")) {
            assertThat(event.has(key)).isFalse()
        }
        assertThat(text).doesNotContain("\"timezone\"")
        assertThat(text).doesNotContain("\"locale\"")
        assertThat(text).doesNotContain("\"session\"")
        assertThat(text).doesNotContain("\"ip_address\"")
        assertThat(text).doesNotContain("EXAMPLE_T\"")
        assertThat(text).contains("EXAMPLE_FAILURE")
        assertThat(text).contains("<redacted>")
        assertThat(event.getString("release")).contains("@")
        assertThat(event.getJSONObject("exception").getJSONArray("values").length()).isAtLeast(1)
    }

    @Test
    fun `when off, nothing is sent`() {
        val reporter = CrashReporter(context, fakeDsn())
        reporter.setEnabled(false)
        crash()

        assertThat(server.takeRequest(2, TimeUnit.SECONDS)).isNull()
        assertThat(server.requestCount).isEqualTo(0)
    }

    @Test
    fun `turning it off again stops sending`() {
        val reporter = CrashReporter(context, fakeDsn())
        reporter.setEnabled(true)
        reporter.setEnabled(false)
        crash()

        assertThat(server.takeRequest(2, TimeUnit.SECONDS)).isNull()
        assertThat(server.requestCount).isEqualTo(0)
    }

    @Test
    fun `without an address it is unavailable and opting in sends nothing`() {
        val reporter = CrashReporter(context, "")
        reporter.setEnabled(true)
        crash()

        assertThat(reporter.isAvailable).isFalse()
        assertThat(Sentry.isEnabled()).isFalse()
        assertThat(server.requestCount).isEqualTo(0)
    }
}
