package app.lusk.virga.feature.remotes

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import app.lusk.virga.core.common.model.Remote
import app.lusk.virga.core.rclone.oauth.OAuthProviders
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The file browser hands an account to the Accounts screen, which signs in on arrival. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h640dp-normal-long-notround-any-420dpi-keyshidden-nonav")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RemotesScreenAutoReauthTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun vm(remotes: List<Remote>): RemotesViewModel =
        mockk(relaxed = true) {
            every { uiState } returns MutableStateFlow(RemotesUiState(remotes = remotes))
            every { launchUrl } returns MutableStateFlow(null)
            every { providers } returns MutableStateFlow(null)
            every { oauthProviders } returns OAuthProviders.All
            every { pickerEntries() } returns null
        }

    private fun render(vm: RemotesViewModel, auto: String?) {
        composeRule.setContent {
            MaterialTheme {
                Surface(Modifier.fillMaxSize()) {
                    RemotesScreen(onOpenBrowser = {}, autoReauthRemote = auto, viewModel = vm)
                }
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun startsSigningInOnce_whenAccountIsListed() {
        val v = vm(listOf(Remote("Google", "drive")))
        render(v, "Google")
        verify(exactly = 1) { v.reauthRemote("Google") }
    }

    @Test
    fun doesNothing_whenAccountIsNotListed() {
        val v = vm(listOf(Remote("Other", "drive")))
        render(v, "Google")
        verify(exactly = 0) { v.reauthRemote(any()) }
    }

    @Test
    fun doesNothing_withoutAnAutoReauthAccount() {
        val v = vm(listOf(Remote("Google", "drive")))
        render(v, null)
        verify(exactly = 0) { v.reauthRemote(any()) }
    }
}
