package app.lusk.virga.onboarding

import android.os.Environment
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.lusk.virga.core.datastore.AppPreferences
import app.lusk.virga.core.datastore.PreferencesRepository
import com.google.common.truth.Truth.assertThat
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

/**
 * Stubs [Environment.isExternalStorageManager] so composables that call it on
 * API 30+ don't throw ArrayIndexOutOfBoundsException under Robolectric 4.x.
 * Returning `false` keeps the screen in the "grant needed" state.
 */
@Implements(Environment::class)
class ShadowEnvNoManagerOnboarding : org.robolectric.shadows.ShadowEnvironment() {
    companion object {
        @JvmStatic
        @Implementation
        fun isExternalStorageManager(): Boolean = false
    }
}

// Shared scaffolding for [OnboardingPageCompositionTest]. These are navigation/render
// helpers, not assertions, so they live at file scope (as ComposeContentTestRule
// extensions) to keep the test class under detekt's per-class function limit.

// Minimal PreferencesRepository mock — matches the pattern in OnboardingScreenshotTest.
private val onboardingPrefs: PreferencesRepository = mockk(relaxed = true) {
    every { preferences } returns flowOf(AppPreferences())
}

private fun onboardingViewModel() = OnboardingViewModel(onboardingPrefs)

// Final-page primary CTA label, asserted across several tests — hoisted to avoid
// StringLiteralDuplication.
private const val FIRST_REMOTE_CTA = "Add your first remote"

/** Render [OnboardingScreen] in a MaterialTheme surface and wait for initial idle. */
private fun ComposeContentTestRule.setOnboarding(
    onFinished: () -> Unit = {},
    onAddFirstRemote: () -> Unit = {},
) {
    setContent {
        MaterialTheme {
            Surface(modifier = Modifier.fillMaxSize()) {
                OnboardingScreen(
                    onFinished = onFinished,
                    onAddFirstRemote = onAddFirstRemote,
                    viewModel = onboardingViewModel(),
                )
            }
        }
    }
    waitForIdle()
}

/**
 * Advances through one permission page by declining it.
 */
private fun ComposeContentTestRule.advanceThroughPermissionPage() {
    // Declining is always possible: "Continue without" moves on without launching
    // any system page (the permission is never granted under Robolectric).
    onNodeWithText("Continue without").performClick()
    waitForIdle()
}

/**
 * The storage page exists only where all-files access can be requested
 * (SDCARD_ACCESS_AVAILABLE: github/fdroid). On Play there is nothing to advance.
 */
private fun ComposeContentTestRule.advanceStorageIfPresent() {
    if (app.lusk.virga.BuildConfig.SDCARD_ACCESS_AVAILABLE) advanceThroughPermissionPage()
}

/** Advances a single ordinary (non-permission) page with one Next tap. */
private fun ComposeContentTestRule.advancePage() {
    onNodeWithText("Next").performClick()
    waitForIdle()
}

/**
 * The crash-reporting consent page (github/play flavors — BuildConfig
 * CRASH_REPORTING_AVAILABLE) sits between the last permission page and the final
 * first-remote page. It's an ordinary (non-permission) page, so one Next tap
 * advances it. Absent on fdroid, where this is a no-op.
 */
private fun ComposeContentTestRule.advanceCrashConsentIfPresent() {
    if (app.lusk.virga.BuildConfig.CRASH_REPORTING_AVAILABLE) advancePage()
}

/**
 * Robolectric / Compose interaction tests for [OnboardingScreen] covering
 * the API-dependent page composition and the final-page CTA callbacks introduced
 * in D6 (commit 95172c7, feat/0.3.0-onboarding).
 *
 * Two SDK configurations:
 *  - API 34 (TIRAMISU+): 5 pages: welcome → storage → battery → notif → first-remote.
 *  - API 28 (pre-TIRAMISU): 4 pages: welcome → storage → battery → first-remote.
 *
 * Navigation strategy for permission pages:
 *   On each unsatisfied permission page the primary button names its action ("Open
 *   ... settings") and a "Continue without" button moves on. Tests decline, so reaching
 *   the final page from welcome costs 1 tap (welcome) + 1 tap per permission page
 *   (storage only where SDCARD_ACCESS_AVAILABLE, battery, notif on API 33+).
 *
 * [ShadowEnvNoManagerOnboarding] prevents the AIOOBE that Robolectric throws when
 * `isExternalStorageManager()` is called on API 30+.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OnboardingPageCompositionTest {

    @get:Rule
    val composeRule = createComposeRule()

    // ── API 34: notifications page is present (page count = 5) ─────────────────

    @Test
    @Config(sdk = [34], shadows = [ShadowEnvNoManagerOnboarding::class])
    fun `should display notifications rationale title on API 34 after advancing to notif page`() {
        composeRule.setOnboarding()

        // welcome → next page: one tap (welcome is not a permission page)
        composeRule.advancePage()
        // storage → battery: one tap (the storage page is absent on Play)
        composeRule.advanceStorageIfPresent()
        // battery → notif: one tap
        composeRule.advanceThroughPermissionPage()

        // The page after battery on API 34 is the notifications page.
        composeRule.onNodeWithText("Stay informed").assertIsDisplayed()
    }

    @Test
    @Config(sdk = [34], shadows = [ShadowEnvNoManagerOnboarding::class])
    fun `should show five pages on API 34 — final page reached after five advances`() {
        composeRule.setOnboarding()

        // Navigate to final page: welcome→storage (1), storage→battery (2), battery→notif (2),
        // notif→first-remote (2) = 7 taps total.
        composeRule.advancePage()
        composeRule.advanceStorageIfPresent()
        composeRule.advanceThroughPermissionPage()
        composeRule.advanceThroughPermissionPage()
        composeRule.advanceCrashConsentIfPresent()

        // On the final page the primary button reads "Add your first remote".
        composeRule.onNodeWithText(FIRST_REMOTE_CTA).assertIsDisplayed()
    }

    // ── API 28: notifications page is absent (page count = 4) ──────────────────

    @Test
    @Config(sdk = [28])
    fun `should not display notifications rationale title on API 28`() {
        composeRule.setOnboarding()

        // Advance all the way through the pager on API 28:
        // welcome→storage (1), storage→battery (2), battery→first-remote (2) = 5 taps.
        composeRule.advancePage()
        composeRule.advanceStorageIfPresent()
        composeRule.advanceThroughPermissionPage()
        composeRule.advanceCrashConsentIfPresent()

        // "Stay informed" is the notif page title — it must never appear.
        composeRule.onNodeWithText("Stay informed").assertDoesNotExist()
        // We are on the final page (first-remote) — verify the CTA is visible.
        composeRule.onNodeWithText(FIRST_REMOTE_CTA).assertIsDisplayed()
    }

    @Test
    @Config(sdk = [28])
    fun `should reach final page in four advances on API 28 without a notifications page`() {
        composeRule.setOnboarding()

        composeRule.advancePage()
        composeRule.advanceStorageIfPresent()
        composeRule.advanceThroughPermissionPage()
        composeRule.advanceCrashConsentIfPresent()

        // "Add your first cloud account" is the first-remote page title.
        composeRule.onNodeWithText("Add your first cloud account").assertIsDisplayed()
    }

    // ── Final-page CTAs: API 34 ─────────────────────────────────────────────────

    @Test
    @Config(sdk = [34], shadows = [ShadowEnvNoManagerOnboarding::class])
    fun `should invoke onAddFirstRemote when primary CTA tapped on final page on API 34`() {
        var addFirstRemoteInvoked = false

        composeRule.setOnboarding(onAddFirstRemote = { addFirstRemoteInvoked = true })

        // Navigate to final page (page 4 on API 34).
        composeRule.advancePage()
        composeRule.advanceStorageIfPresent()
        composeRule.advanceThroughPermissionPage()
        composeRule.advanceThroughPermissionPage()
        composeRule.advanceCrashConsentIfPresent()

        composeRule.onNodeWithText(FIRST_REMOTE_CTA).performClick()
        composeRule.waitForIdle()

        assertThat(addFirstRemoteInvoked).isTrue()
    }

    @Test
    @Config(sdk = [34], shadows = [ShadowEnvNoManagerOnboarding::class])
    fun `should invoke onFinished when Get started tapped on final page on API 34`() {
        var finishedInvoked = false

        composeRule.setOnboarding(onFinished = { finishedInvoked = true })

        // Navigate to final page (page 4 on API 34).
        composeRule.advancePage()
        composeRule.advanceStorageIfPresent()
        composeRule.advanceThroughPermissionPage()
        composeRule.advanceThroughPermissionPage()
        composeRule.advanceCrashConsentIfPresent()

        composeRule.onNodeWithText("Get started").performClick()
        composeRule.waitForIdle()

        assertThat(finishedInvoked).isTrue()
    }

    // ── Final-page CTAs: API 28 ─────────────────────────────────────────────────

    @Test
    @Config(sdk = [28])
    fun `should invoke onAddFirstRemote when primary CTA tapped on final page on API 28`() {
        var addFirstRemoteInvoked = false

        composeRule.setOnboarding(onAddFirstRemote = { addFirstRemoteInvoked = true })

        // Navigate to final page (page 3 on API 28).
        composeRule.advancePage()
        composeRule.advanceStorageIfPresent()
        composeRule.advanceThroughPermissionPage()
        composeRule.advanceCrashConsentIfPresent()

        composeRule.onNodeWithText(FIRST_REMOTE_CTA).performClick()
        composeRule.waitForIdle()

        assertThat(addFirstRemoteInvoked).isTrue()
    }

    @Test
    @Config(sdk = [28])
    fun `should invoke onFinished when Get started tapped on final page on API 28`() {
        var finishedInvoked = false

        composeRule.setOnboarding(onFinished = { finishedInvoked = true })

        // Navigate to final page (page 3 on API 28).
        composeRule.advancePage()
        composeRule.advanceStorageIfPresent()
        composeRule.advanceThroughPermissionPage()
        composeRule.advanceCrashConsentIfPresent()

        composeRule.onNodeWithText("Get started").performClick()
        composeRule.waitForIdle()

        assertThat(finishedInvoked).isTrue()
    }

    // ── Welcome-page Skip CTA ───────────────────────────────────────────────────

    @Test
    @Config(sdk = [34], shadows = [ShadowEnvNoManagerOnboarding::class])
    fun `should invoke onFinished when Skip tapped on the welcome page`() {
        var finishedInvoked = false

        composeRule.setOnboarding(onFinished = { finishedInvoked = true })

        // Welcome is page 0, where the secondary button reads "Skip" (it becomes
        // "Back" on every later page); tapping it completes onboarding immediately.
        composeRule.onNodeWithText("Skip").performClick()
        composeRule.waitForIdle()

        assertThat(finishedInvoked).isTrue()
    }

    // ── Crash-consent page + toggle (github/play — CRASH_REPORTING_AVAILABLE) ────

    @Test
    @Config(sdk = [34], shadows = [ShadowEnvNoManagerOnboarding::class])
    fun `should render crash-consent page and flip the switch when crash reporting is available`() {
        // Absent on fdroid (no Sentry compiled in), so skip there rather than fail.
        assumeTrue(app.lusk.virga.BuildConfig.CRASH_REPORTING_AVAILABLE)

        composeRule.setOnboarding()

        // welcome→storage (1), storage→battery (2), battery→notif (2), notif→consent (2).
        composeRule.advancePage()
        composeRule.advanceStorageIfPresent()
        composeRule.advanceThroughPermissionPage()
        composeRule.advanceThroughPermissionPage()

        // The consent page is now showing; its Switch starts off in every flavor.
        composeRule.onNodeWithText("Help improve Virga").assertIsDisplayed()
        val toggle = composeRule.onNode(isToggleable())
        toggle.assertIsOff()

        // Tapping the Switch exercises the onToggle callback and flips the state.
        // The page scrolls (the explanation is long on a small test screen), so bring
        // the switch into view before tapping it.
        toggle.performScrollTo()
        toggle.performClick()
        composeRule.waitForIdle()
        toggle.assertIsOn()
    }

    // ── Permission pages say what they do and can be declined ───────────────────

    @Test
    @Config(sdk = [34], shadows = [ShadowEnvNoManagerOnboarding::class])
    fun `storage page exists only where all-files access is available`() {
        composeRule.setOnboarding()
        composeRule.advancePage()

        if (app.lusk.virga.BuildConfig.SDCARD_ACCESS_AVAILABLE) {
            composeRule.onNodeWithText("Storage access").assertIsDisplayed()
            composeRule.onNodeWithText("Open storage settings").assertIsDisplayed()
        } else {
            // Play: no storage page, no "not yet granted" status; battery comes first.
            composeRule.onNodeWithText("Storage access").assertDoesNotExist()
            composeRule.onNodeWithText("Storage access not yet granted.").assertDoesNotExist()
            composeRule.onNodeWithText("Keep syncing in the background").assertIsDisplayed()
        }
    }

    @Test
    @Config(sdk = [34], shadows = [ShadowEnvNoManagerOnboarding::class])
    fun `battery page button says what it does and can be declined`() {
        composeRule.setOnboarding()
        composeRule.advancePage()
        composeRule.advanceStorageIfPresent()

        composeRule.onNodeWithText("Keep syncing in the background").assertIsDisplayed()
        composeRule.onNodeWithText("Open battery settings").assertIsDisplayed()
        composeRule.onNodeWithText("Continue without").assertIsDisplayed()
        composeRule.onNodeWithText("Next").assertDoesNotExist()
    }
}
