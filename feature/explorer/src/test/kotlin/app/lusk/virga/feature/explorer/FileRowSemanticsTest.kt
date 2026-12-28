package app.lusk.virga.feature.explorer

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** TalkBack-facing semantics of file browser rows and the sort menu. */
@OptIn(ExperimentalFoundationApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class FileRowSemanticsTest {

    @get:Rule
    val composeRule = createComposeRule()

    private var clicks = 0

    private fun showRow(isDir: Boolean, selectionMode: Boolean, isSelected: Boolean) {
        clicks = 0
        composeRule.setContent {
            Box(
                Modifier
                    .combinedClickable(onClick = { clicks++ })
                    .fileRowSemantics(
                        description = "Row",
                        isDir = isDir,
                        selectionMode = selectionMode,
                        isSelected = isSelected,
                        openFolderLabel = "Open folder",
                    ),
            ) { Text("Row") }
        }
    }

    @Test
    fun folderOutsideSelectionModeOffersOpenFolderAndKeepsItsClick() {
        showRow(isDir = true, selectionMode = false, isSelected = false)
        val row = composeRule.onNodeWithContentDescription("Row")
        row.assert(SemanticsMatcher("open-folder label") {
            it.config.getOrNull(SemanticsActions.OnClick)?.label == "Open folder"
        })
        row.performSemanticsAction(SemanticsActions.OnClick)
        assertThat(clicks).isEqualTo(1)
    }

    @Test
    fun folderInSelectionModeTogglesInsteadOfOpening() {
        showRow(isDir = true, selectionMode = true, isSelected = false)
        val row = composeRule.onNodeWithContentDescription("Row")
        row.assert(SemanticsMatcher("no open-folder label") {
            it.config.getOrNull(SemanticsActions.OnClick)?.label != "Open folder"
        })
        row.performClick()
        // The row's own click handler (select toggle in the screen) runs, not a folder open.
        assertThat(clicks).isEqualTo(1)
    }

    private fun assertToggleState(selected: Boolean) {
        showRow(isDir = true, selectionMode = true, isSelected = selected)
        val expected = if (selected) ToggleableState.On else ToggleableState.Off
        composeRule.onNodeWithContentDescription("Row").assert(
            SemanticsMatcher("toggleable state $expected") {
                it.config.getOrNull(SemanticsProperties.ToggleableState) == expected
            },
        )
    }

    @Test
    fun selectedRowAnnouncesChecked() = assertToggleState(selected = true)

    @Test
    fun unselectedRowAnnouncesNotChecked() = assertToggleState(selected = false)

    @Test
    fun filesOutsideSelectionModeAreNotToggleable() {
        showRow(isDir = false, selectionMode = false, isSelected = false)
        composeRule.onNodeWithContentDescription("Row").assert(
            SemanticsMatcher("no toggle state") {
                it.config.getOrNull(SemanticsProperties.ToggleableState) == null
            },
        )
    }

    @Test
    fun sortOptionMarksTheActiveChoiceBeyondColor() {
        composeRule.setContent {
            MaterialTheme {
                SortOption(label = "Name (A-Z)", selected = true, onClick = {})
                SortOption(label = "Size", selected = false, onClick = {})
            }
        }
        composeRule.onNode(
            SemanticsMatcher("selected") { it.config.getOrNull(SemanticsProperties.Selected) == true },
        ).assertExists()
        composeRule.onNodeWithText("Name (A-Z)").assertExists()
    }
}
