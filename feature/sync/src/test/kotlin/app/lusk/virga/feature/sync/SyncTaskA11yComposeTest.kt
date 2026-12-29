package app.lusk.virga.feature.sync

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import app.lusk.virga.core.common.model.SyncDirection
import app.lusk.virga.core.common.model.SyncTask
import app.lusk.virga.core.designsystem.theme.VirgaTheme
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** TalkBack-facing semantics of the task card and the schedule time steppers. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class SyncTaskA11yComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val task = SyncTask(
        id = 1L,
        name = "DCIM backup",
        sourcePath = "/storage/emulated/0/DCIM",
        remoteName = "gdrive",
        remotePath = "/Backup/DCIM",
        direction = SyncDirection.UPLOAD,
        intervalMinutes = 60,
    )

    private fun showCard(inSelectionMode: Boolean = false, onClick: () -> Unit) {
        composeRule.setContent {
            VirgaTheme {
                SyncTaskCard(
                    task = task,
                    latestRun = null,
                    selected = false,
                    inSelectionMode = inSelectionMode,
                    onSyncNow = {},
                    onCancelSync = {},
                    onToggleEnabled = {},
                    onClick = onClick,
                    onLongClick = {},
                    onDuplicate = {},
                    onEdit = {},
                    onOpenHistory = {},
                    onDelete = {},
                )
            }
        }
    }

    @Test
    fun cardSaysWhetherTheRunIsWaitingOrRetryingAndKeepsCancel() {
        composeRule.setContent {
            VirgaTheme {
                SyncTaskCard(
                    task = task,
                    latestRun = null,
                    selected = false,
                    inSelectionMode = false,
                    retrying = true,
                    onSyncNow = {},
                    onCancelSync = {},
                    onToggleEnabled = {},
                    onClick = {},
                    onLongClick = {},
                    onDuplicate = {},
                    onEdit = {},
                    onOpenHistory = {},
                    onDelete = {},
                )
            }
        }
        composeRule.onNodeWithText(
            "Waiting to try again after an error. It will start by itself, or choose Run in the task list" +
                " menu to start it now. It may still wait for a network connection.",
        ).assertExists()
        composeRule.onAllNodesWithContentDescription("Cancel sync").assertCountEquals(1)
    }

    @Test
    fun cardOpensTheTaskWhenActivatedThroughAccessibility() {
        var opened = 0
        showCard { opened++ }
        val card = composeRule.onNode(
            SemanticsMatcher("open-task click action") {
                it.config.getOrNull(SemanticsActions.OnClick)?.label == "Open task"
            },
        )
        card.performSemanticsAction(SemanticsActions.OnClick)
        assertThat(opened).isEqualTo(1)
    }

    @Test
    fun cardStillOpensOnTouch() {
        var opened = 0
        showCard { opened++ }
        composeRule.onNode(hasClickAction() and SemanticsMatcher("card") {
            it.config.getOrNull(SemanticsActions.OnClick)?.label == "Open task"
        }).performClick()
        assertThat(opened).isEqualTo(1)
    }

    @Test
    fun cardIsNotLabeledOpenTaskInSelectionMode() {
        showCard(inSelectionMode = true) {}
        composeRule.onAllNodes(
            SemanticsMatcher("open-task label") {
                it.config.getOrNull(SemanticsActions.OnClick)?.label == "Open task"
            },
        ).assertCountEquals(0)
    }

    @Test
    fun enableSwitchNamesTheTask() {
        showCard {}
        composeRule.onNodeWithContentDescription("Automatic sync for DCIM backup").assertExists()
    }

    @Test
    fun hourAndMinuteSteppersHaveDistinctLabels() {
        composeRule.setContent {
            VirgaTheme { TimeStepperRow(hour = 9, minute = 30, onTimeChange = { _, _ -> }) }
        }
        for (label in listOf("Decrease hour", "Increase hour", "Decrease minutes", "Increase minutes")) {
            composeRule.onAllNodesWithContentDescription(label).assertCountEquals(1)
        }
    }
}
