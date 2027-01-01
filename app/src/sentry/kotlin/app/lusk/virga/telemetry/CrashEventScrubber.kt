package app.lusk.virga.telemetry

import app.lusk.virga.core.common.util.Redaction
import io.sentry.SentryEvent
import io.sentry.protocol.OperatingSystem
import io.sentry.protocol.SentryStackTrace

/**
 * Cuts a crash event down to what the privacy policy lists: app version (the release),
 * Android version, error message and stack trace. Everything else the SDK attaches
 * (install ID, device model, locale, time zone, breadcrumbs, tags, extras) is dropped,
 * and the text that is kept has tokens and local/SAF paths redacted.
 *
 * `debugMeta` is deliberately left alone: it carries only the R8 mapping ID that Sentry
 * uses to turn obfuscated frames back into class and method names.
 */
internal object CrashEventScrubber {
    fun scrub(event: SentryEvent): SentryEvent {
        scrubMessage(event)
        event.exceptions?.forEach { ex ->
            ex.value = ex.value?.let(::redact)
            scrubFrames(ex.stacktrace)
        }
        // Thread dumps (added to ANR events) are stack traces too: same treatment.
        event.threads?.forEach { scrubFrames(it.stacktrace) }
        stripIdentifiers(event)
        return event
    }

    // Frame paths can hold local + SAF paths; captured locals can hold anything.
    private fun scrubFrames(trace: SentryStackTrace?) {
        trace?.frames?.forEach { f ->
            f.filename = f.filename?.let(::redact)
            f.absPath = f.absPath?.let(::redact)
            f.vars = null
        }
    }

    private fun scrubMessage(event: SentryEvent) {
        event.message?.let { m ->
            // formatted is the interpolated string, message the raw template, params the args.
            m.formatted = m.formatted?.let(::redact)
            m.message = m.message?.let(::redact)
            m.params = m.params?.map(::redact)
        }
    }

    private fun stripIdentifiers(event: SentryEvent) {
        val contexts = event.contexts
        val os = contexts.operatingSystem
        contexts.keys().toList().forEach { contexts.remove(it) }
        if (os != null) {
            // Android version only: no kernel version, build string or root flag.
            contexts.setOperatingSystem(OperatingSystem().also { it.name = os.name; it.version = os.version })
        }
        event.user = null
        event.breadcrumbs = null
        event.tags = null
        event.setExtras(null)
        event.request = null
        event.serverName = null
        event.dist = null
        event.setModules(null)
    }

    private fun redact(text: String): String = Redaction.secretsAndPaths(text)
}
