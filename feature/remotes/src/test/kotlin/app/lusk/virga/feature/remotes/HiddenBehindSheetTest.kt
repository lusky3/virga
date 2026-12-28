package app.lusk.virga.feature.remotes

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import app.lusk.virga.core.designsystem.component.hiddenBehindSheet
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The screen behind an open sheet is hidden from TalkBack; without a sheet it is untouched. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h640dp-normal-long-notround-any-420dpi-keyshidden-nonav")
class HiddenBehindSheetTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val hiddenFromAccessibility = SemanticsMatcher("hidden from accessibility") { node ->
        node.config.any { it.key.name == "HideFromAccessibility" || it.key.name == "InvisibleToUser" }
    }

    private fun show(sheetOpen: Boolean) {
        composeRule.setContent {
            Box(Modifier.testTag("bg").hiddenBehindSheet(sheetOpen)) { Text("Screen") }
        }
    }

    @Test
    fun backgroundIsHiddenWhileASheetIsOpen() {
        show(sheetOpen = true)
        composeRule.onNodeWithTag("bg", useUnmergedTree = true).assert(hiddenFromAccessibility)
    }

    @Test
    fun backgroundIsUntouchedWithoutASheet() {
        show(sheetOpen = false)
        composeRule.onNodeWithTag("bg", useUnmergedTree = true).assert(!hiddenFromAccessibility)
    }
}
