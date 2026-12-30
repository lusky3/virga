package app.lusk.virga.feature.sync

import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import app.lusk.virga.core.common.dispatchers.DefaultDispatcherProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Robolectric coverage for the Share action of [LogViewerScreen]. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h640dp-normal-long-notround-any-420dpi-keyshidden-nonav")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LogViewerScreenTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun shareAction_launchesAChooserTitledShareLog() {
        val viewModel = LogViewerViewModel(DefaultDispatcherProvider())
        composeRule.setContent {
            MaterialTheme {
                LogViewerScreen(
                    logPath = "/nonexistent/EXAMPLE.log",
                    onBack = {},
                    viewModel = viewModel,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription("Share log").performClick()

        val started = Shadows.shadowOf(composeRule.activity).nextStartedActivity
        assertThat(started.action).isEqualTo(Intent.ACTION_CHOOSER)
        assertThat(started.getCharSequenceExtra(Intent.EXTRA_TITLE).toString()).isEqualTo("Share log")
    }
}
