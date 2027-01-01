package app.lusk.virga.telemetry

import android.content.Context
import app.lusk.virga.BuildConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import io.sentry.Sentry
import io.sentry.SentryOptions
import io.sentry.android.core.SentryAndroid
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Opt-in crash reporting. Virga ships "no tracking" by default, so Sentry's manifest
 * auto-init is disabled (see AndroidManifest `io.sentry.auto-init` = false) and the SDK
 * is initialized here ONLY when both:
 *   1. a DSN is configured at build time ([isAvailable]) — empty in contributor/CI/F-Droid
 *      builds that don't supply one, and
 *   2. the user has turned on the Settings toggle (observed in VirgaApplication).
 *
 * Privacy posture: an event keeps only the release (app version), the Android version, the
 * error message and the stack trace, as the privacy policy says. The SDK adds more (install
 * ID, device model, locale, time zone, breadcrumbs) in event processors that run BEFORE
 * `beforeSend` (verified in sentry 8.43.0 `SentryClient.captureEvent`), so
 * [CrashEventScrubber] removes it there. Breadcrumbs and automatic session tracking are
 * switched off at the source. Remote names are NOT reliably removed from error text, so no
 * UI text may claim they are.
 */
@Singleton
class CrashReporter internal constructor(
    private val context: Context,
    private val dsn: String,
) {
    /** Hilt entry point: the address is the one baked in at build time. */
    @Inject
    constructor(@ApplicationContext context: Context) : this(context, BuildConfig.SENTRY_DSN)

    /** True only when a DSN was baked in; without one, opting in is a no-op. */
    val isAvailable: Boolean get() = dsn.isNotBlank()

    @Volatile private var initialized = false

    /** Idempotent. Enables (initializes) or disables (closes) the Sentry SDK. */
    @Synchronized
    fun setEnabled(enabled: Boolean) {
        if (enabled == initialized) return
        if (enabled) {
            if (dsn.isBlank()) return // nothing to initialize
            SentryAndroid.init(context) { options ->
                options.dsn = dsn
                options.release =
                    "${BuildConfig.APPLICATION_ID}@${BuildConfig.VERSION_NAME}+${BuildConfig.VERSION_CODE}"
                options.environment = if (BuildConfig.DEBUG) "debug" else "release"
                // Privacy: never attach device PII (IP, device name).
                options.isSendDefaultPii = false
                options.isEnableSystemEventBreadcrumbs = false
                options.isEnableNetworkEventBreadcrumbs = false
                // Cut every outgoing event down to what the privacy policy lists.
                options.beforeSend = SentryOptions.BeforeSendCallback { event, _ -> CrashEventScrubber.scrub(event) }
                // The privacy text promises no breadcrumbs, device details or install ID:
                // keep no trail, send no session pings (they carry an install ID), and
                // let CrashEventScrubber strip what the SDK still adds to the event.
                options.maxBreadcrumbs = 0
                options.isEnableAutoSessionTracking = false
            }
            initialized = true
        } else {
            Sentry.close()
            initialized = false
        }
    }
}
