package app.lusk.virga.feature.explorer

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.lusk.virga.core.common.dispatchers.DispatcherProvider
import app.lusk.virga.core.common.error.VirgaError
import app.lusk.virga.core.common.model.Remote
import app.lusk.virga.core.data.FileBrowserRepository
import app.lusk.virga.core.data.RemoteFolderPickStore
import app.lusk.virga.core.data.RemoteRepository
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FileBrowserSignInScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun viewModel(error: Throwable): FileBrowserViewModel {
        val fileBrowser: FileBrowserRepository = mockk(relaxed = true) {
            coEvery { list(any(), any()) } throws error
        }
        val remoteRepo: RemoteRepository = mockk(relaxed = true) {
            every { remotes } returns flowOf(listOf(Remote("Google", "drive")))
        }
        val dispatchers: DispatcherProvider = mockk(relaxed = true) {
            every { main } returns Dispatchers.Unconfined
            every { default } returns Dispatchers.Unconfined
            every { io } returns Dispatchers.Unconfined
        }
        return FileBrowserViewModel(fileBrowser, remoteRepo, dispatchers, RemoteFolderPickStore())
    }

    @Test
    fun signInError_showsPlainWordsAndOneTapSignIn() {
        val vm = viewModel(VirgaError.Rclone(message = "empty token found - please run \"rclone config reconnect Google:\""))
        vm.selectRemote("Google")
        var signedInTo: String? = null
        composeRule.setContent {
            MaterialTheme { FileBrowserScreen(onBack = {}, onSignInAgain = { signedInTo = it }, viewModel = vm) }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(
            "Virga needs you to sign in to \"Google\" again. Your tasks and settings are kept.",
        ).assertIsDisplayed()
        composeRule.onNodeWithText("Sign in again").performClick()
        assertEquals("Google", signedInTo)
    }

    @Test
    fun otherError_keepsRetry() {
        val vm = viewModel(VirgaError.Rclone(message = "directory not found"))
        vm.selectRemote("Google")
        composeRule.setContent { MaterialTheme { FileBrowserScreen(onBack = {}, viewModel = vm) } }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Retry").assertIsDisplayed()
    }
}
