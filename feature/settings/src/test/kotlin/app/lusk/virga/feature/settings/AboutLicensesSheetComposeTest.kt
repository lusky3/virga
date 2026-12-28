package app.lusk.virga.feature.settings

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import app.lusk.virga.core.designsystem.theme.VirgaTheme
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private const val LICENSES_LABEL = "Open-source licenses"
private const val ABOUT_TITLE = "About"
private const val DISMISS_SCRIM_CD = "Dismiss"
private const val RCLONE_LABEL = "rclone"

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h1200dp-xxhdpi")
class AboutLicensesSheetComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun licensesSheet_drawsAfterScaffold_soPageDoesNotCoverIt() {
        composeRule.setContent {
            VirgaTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    AboutScreen(
                        onBack = {},
                        onViewChangelog = {},
                        distribution = "github",
                        rcloneVersion = "v1.74.2",
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(LICENSES_LABEL).performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(RCLONE_LABEL).assertIsDisplayed()

        // Pre-order semantics walk follows Compose sibling composition/draw order.
        // The sheet's scrim and content must appear AFTER the Scaffold's title so
        // the sheet paints on top of the page rather than behind it.
        val labels = mutableListOf<String>()
        collectLabels(composeRule.onRoot(useUnmergedTree = true).fetchSemanticsNode(), labels)
        val aboutIndex = labels.indexOf(ABOUT_TITLE)
        val scrimIndex = labels.indexOf(DISMISS_SCRIM_CD)
        val rcloneIndex = labels.indexOf(RCLONE_LABEL)

        assertThat(aboutIndex).isAtLeast(0)
        assertThat(scrimIndex).isGreaterThan(aboutIndex)
        assertThat(rcloneIndex).isGreaterThan(aboutIndex)

        // Tapping the exposed top strip of the scrim dismisses the sheet cleanly.
        composeRule.onNodeWithContentDescription(DISMISS_SCRIM_CD).performTouchInput {
            click(Offset(centerX, 20f))
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(RCLONE_LABEL).assertDoesNotExist()
    }
}

private fun collectLabels(node: SemanticsNode, out: MutableList<String>) {
    node.config.getOrNull(SemanticsProperties.Text)?.forEach { out.add(it.text) }
    node.config.getOrNull(SemanticsProperties.ContentDescription)?.forEach { out.add(it) }
    node.children.forEach { child -> collectLabels(child, out) }
}
