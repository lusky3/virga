package app.lusk.virga.lock

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AppLockGateTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun show(resolved: Boolean, locked: Boolean, onUnlock: () -> Unit = {}) {
        composeRule.setContent {
            MaterialTheme {
                AppLockGateContent(resolved = resolved, locked = locked, onUnlock = onUnlock) {
                    Text("Accounts: gdrive")
                    Text("Tasks: Photos backup")
                }
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun `should show no accounts or tasks while locked`() {
        show(resolved = true, locked = true)
        composeRule.onNodeWithText("Accounts: gdrive").assertDoesNotExist()
        composeRule.onNodeWithText("Tasks: Photos backup").assertDoesNotExist()
        composeRule.onNodeWithText("Virga is locked").assertIsDisplayed()
    }

    @Test
    fun `should ask for unlock when locked`() {
        var prompts = 0
        show(resolved = true, locked = true) { prompts++ }
        assertThat(prompts).isAtLeast(1)
    }

    @Test
    fun `should show nothing until the lock setting is known`() {
        show(resolved = false, locked = false)
        composeRule.onNodeWithText("Accounts: gdrive").assertDoesNotExist()
        composeRule.onNodeWithText("Virga is locked").assertDoesNotExist()
    }

    @Test
    fun `should show the content when app lock is off or unlocked`() {
        show(resolved = true, locked = false)
        composeRule.onNodeWithText("Accounts: gdrive").assertIsDisplayed()
        composeRule.onNodeWithText("Tasks: Photos backup").assertIsDisplayed()
    }
}
