package app.lusk.virga.feature.remotes

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.robolectric.RuntimeEnvironment
import app.lusk.virga.core.common.model.Remote
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RemoteCardMenuTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun openMenu(remote: Remote, onReauth: () -> Unit = {}) {
        composeRule.setContent {
            MaterialTheme {
                RemoteCard(remote = remote, onOpenBrowser = {}, onCreateTask = {}, onDelete = {}, onReauth = onReauth)
            }
        }
        val desc = RuntimeEnvironment.getApplication()
            .getString(R.string.remotes_card_cd_overflow)
        composeRule.onNodeWithContentDescription(desc).performClick()
    }

    @Test
    fun unflaggedGoogleAccount_offersSigningInAgain() {
        var taps = 0
        openMenu(Remote("Google", "drive", needsReauth = false)) { taps++ }

        composeRule.onNodeWithText("Re-authenticate").assertIsDisplayed()
        composeRule.onNodeWithText("Sign out").assertIsDisplayed()
        composeRule.onNodeWithText("Re-authenticate").performClick()
        assertEquals(1, taps)
    }

    @Test
    fun sftpAccount_doesNotOfferSigningIn() {
        openMenu(Remote("Server", "sftp"))

        composeRule.onNodeWithText("Delete").assertIsDisplayed()
        composeRule.onNodeWithText("Re-authenticate").assertDoesNotExist()
    }

    @Test
    fun flaggedGoogleAccount_stillOffersSigningInAgain() {
        var taps = 0
        openMenu(Remote("Google", "drive", needsReauth = true)) { taps++ }

        composeRule.onNodeWithText("Re-authenticate").assertIsDisplayed()
        composeRule.onNodeWithText("Re-authenticate").performClick()
        assertEquals(1, taps)
    }
}
