package app.lusk.virga.feature.sync

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import app.lusk.virga.core.common.model.Remote
import app.lusk.virga.core.data.PendingRemoteResult
import app.lusk.virga.core.data.RemoteFolderPickStore
import app.lusk.virga.core.data.RemoteRepository
import app.lusk.virga.core.data.SyncTaskRepository
import app.lusk.virga.sync.SyncScheduler
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private const val TWO_WAY_LABEL = "Two-way"
private const val TWO_WAY_NOTICE = "Two-way sync isn't available for this folder on this device."

/** Two-way must not be offered in the setup wizard for a `content://` folder. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class FirstSyncWizardScreenComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun showDirectionStep(sourcePath: String) {
        val remoteRepository: RemoteRepository = mockk {
            every { remotes } returns flowOf(listOf(Remote(name = "gdrive", type = "drive")))
        }
        val viewModel = FirstSyncWizardViewModel(
            mockk<SyncTaskRepository>(relaxed = true),
            remoteRepository,
            mockk<SyncScheduler>(relaxed = true),
            PendingRemoteResult(),
            RemoteFolderPickStore(),
        )
        viewModel.goNext()
        viewModel.selectRemote("gdrive")
        viewModel.goNext()
        viewModel.applySourcePath(sourcePath)
        viewModel.goNext()
        viewModel.setRemotePath("Backups")
        viewModel.goNext()
        composeRule.setContent {
            FirstSyncWizardScreen(onBack = {}, onAddRemote = {}, onFinished = {}, viewModel = viewModel)
        }
    }

    @Test
    fun safFolder_disablesTwoWayAndExplainsWhy() {
        showDirectionStep("content://com.android.externalstorage.documents/tree/primary%3ADCIM")
        composeRule.onNodeWithText(TWO_WAY_LABEL).assertIsNotEnabled()
        composeRule.onNodeWithText(TWO_WAY_NOTICE).assertIsDisplayed()
    }

    @Test
    fun plainFolder_keepsTwoWayEnabledWithoutNotice() {
        showDirectionStep("/storage/emulated/0/DCIM")
        composeRule.onNodeWithText(TWO_WAY_LABEL).assertIsEnabled()
        composeRule.onNodeWithText(TWO_WAY_NOTICE).assertDoesNotExist()
    }
}
