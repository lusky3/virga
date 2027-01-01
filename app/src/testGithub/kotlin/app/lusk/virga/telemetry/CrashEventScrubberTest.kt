package app.lusk.virga.telemetry

import com.google.common.truth.Truth.assertThat
import io.sentry.Breadcrumb
import io.sentry.SentryEvent
import io.sentry.protocol.DebugImage
import io.sentry.protocol.DebugMeta
import io.sentry.protocol.Device
import io.sentry.protocol.Message
import io.sentry.protocol.OperatingSystem
import io.sentry.protocol.SentryException
import io.sentry.protocol.SentryStackFrame
import io.sentry.protocol.SentryStackTrace
import io.sentry.protocol.SentryThread
import io.sentry.protocol.User
import org.junit.Test

class CrashEventScrubberTest {

    private fun fullEvent(): SentryEvent = SentryEvent().apply {
        release = "app.example@1.2.3+4"
        user = User().apply { id = "EXAMPLE_INSTALL_ID" }
        breadcrumbs = mutableListOf(Breadcrumb("tapped"))
        tags = mutableMapOf("locale" to "en_US")
        setExtra("k", "v")
        serverName = "EXAMPLE_HOST"
        contexts.setDevice(
            Device().apply {
                model = "EXAMPLE_MODEL"
                locale = "en_US"
                timezone = java.util.TimeZone.getTimeZone("UTC")
                id = "EXAMPLE_INSTALL_ID"
            },
        )
        contexts.setOperatingSystem(
            OperatingSystem().apply {
                name = "Android"
                version = "14"
                kernelVersion = "EXAMPLE_KERNEL"
            },
        )
        contexts["culture"] = "en_US"
        message = Message().apply { formatted = "failed token=EXAMPLE_T at /sdcard/Docs" }
        exceptions = listOf(
            SentryException().apply {
                value = "boom password=EXAMPLE_P"
                stacktrace = SentryStackTrace(
                    listOf(
                        SentryStackFrame().apply {
                            filename = "Foo.kt"
                            absPath = "/storage/emulated/0/Foo.kt"
                            vars = mapOf("a" to "EXAMPLE")
                        },
                    ),
                )
            },
        )
    }

    @Test
    fun `drops install id, device, locale, time zone, breadcrumbs and other extras`() {
        val out = CrashEventScrubber.scrub(fullEvent())

        assertThat(out.user).isNull()
        assertThat(out.breadcrumbs).isNull()
        assertThat(out.tags).isNull()
        assertThat(out.extras).isNull()
        assertThat(out.serverName).isNull()
        assertThat(out.contexts.device).isNull()
        assertThat(out.contexts.containsKey("culture")).isFalse()
        assertThat(out.contexts.size()).isEqualTo(1)
    }

    @Test
    fun `keeps app version, Android version, message and stack trace`() {
        val out = CrashEventScrubber.scrub(fullEvent())

        assertThat(out.release).isEqualTo("app.example@1.2.3+4")
        assertThat(out.contexts.operatingSystem?.name).isEqualTo("Android")
        assertThat(out.contexts.operatingSystem?.version).isEqualTo("14")
        assertThat(out.contexts.operatingSystem?.kernelVersion).isNull()
        assertThat(out.exceptions!!.single().stacktrace!!.frames!!.single().filename).isEqualTo("Foo.kt")
        assertThat(out.exceptions!!.single().stacktrace!!.frames!!.single().vars).isNull()
    }

    @Test
    fun `redacts secrets and paths in the kept text`() {
        val out = CrashEventScrubber.scrub(fullEvent())

        assertThat(out.message!!.formatted).isEqualTo("failed token=<redacted> at <path>")
        assertThat(out.exceptions!!.single().value).isEqualTo("boom password=<redacted>")
        assertThat(out.exceptions!!.single().stacktrace!!.frames!!.single().absPath).isEqualTo("<path>")
    }

    @Test
    fun `keeps the mapping id that makes the stack trace readable`() {
        val event = fullEvent().apply {
            debugMeta = DebugMeta().apply {
                images = listOf(DebugImage().apply { type = "proguard"; uuid = "EXAMPLE_MAPPING_ID" })
            }
        }

        val image = CrashEventScrubber.scrub(event).debugMeta!!.images!!.single()

        assertThat(image.type).isEqualTo("proguard")
        assertThat(image.uuid).isEqualTo("EXAMPLE_MAPPING_ID")
    }

    @Test
    fun `cleans frames in thread dumps the same way`() {
        val event = SentryEvent().apply {
            threads = listOf(
                SentryThread(),
                SentryThread().apply {
                    stacktrace = SentryStackTrace(
                        listOf(
                            SentryStackFrame().apply {
                                filename = "/sdcard/Docs/Foo.kt"
                                absPath = "/storage/emulated/0/Foo.kt"
                                vars = mapOf("a" to "EXAMPLE")
                            },
                        ),
                    )
                },
            )
        }

        val frame = CrashEventScrubber.scrub(event).threads!![1].stacktrace!!.frames!!.single()

        assertThat(frame.filename).isEqualTo("<path>")
        assertThat(frame.absPath).isEqualTo("<path>")
        assertThat(frame.vars).isNull()
    }

    @Test
    fun `tolerates an event with nothing attached`() {
        val out = CrashEventScrubber.scrub(SentryEvent())

        assertThat(out.contexts.isEmpty).isTrue()
    }

    @Test
    fun `tolerates missing message parts, stack traces and frame fields`() {
        val event = SentryEvent().apply {
            message = Message().apply { params = listOf("token=EXAMPLE_T") }
            exceptions = listOf(
                SentryException().apply { value = null },
                SentryException().apply { stacktrace = SentryStackTrace(listOf(SentryStackFrame())) },
            )
        }

        val out = CrashEventScrubber.scrub(event)

        assertThat(out.message!!.params).containsExactly("token=<redacted>")
        assertThat(out.message!!.formatted).isNull()
        assertThat(out.exceptions!![0].value).isNull()
        assertThat(out.exceptions!![1].stacktrace!!.frames!!.single().filename).isNull()
    }

    @Test
    fun `an event without an OS context ends with none`() {
        val event = SentryEvent().apply { contexts["culture"] = "en_US" }

        assertThat(CrashEventScrubber.scrub(event).contexts.operatingSystem).isNull()
    }
}
