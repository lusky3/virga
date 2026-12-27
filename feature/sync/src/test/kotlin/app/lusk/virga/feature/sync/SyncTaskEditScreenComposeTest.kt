package app.lusk.virga.feature.sync

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import app.lusk.virga.core.common.model.Remote
import app.lusk.virga.core.data.PendingRemoteResult
import app.lusk.virga.core.data.RemoteFolderPickStore
import app.lusk.virga.core.data.RemoteRepository
import app.lusk.virga.core.data.SyncTaskRepository
import app.lusk.virga.core.datastore.AppPreferences
import app.lusk.virga.core.datastore.PreferencesRepository
import app.lusk.virga.sync.SyncScheduler
import com.google.common.truth.Truth.assertThat
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private const val SAVE_LABEL = "Save"
private const val NAME_FIELD_LABEL = "Task name *"
private const val SOURCE_FIELD_LABEL = "Local path *"
private const val DESTINATION_REQUIRED_ERROR = "Destination is required (e.g. Backups/Photos)"
private const val SAMPLE_NAME = "Photos"
private const val SAMPLE_SOURCE = "/storage/emulated/0/DCIM"
private const val SAMPLE_REMOTE = "gdrive"
private const val SAMPLE_DEST = "Backups"
private const val BW_WIFI_FIELD_LABEL = "Upload limit (Wi-Fi)"

/**
 * Robolectric-backed Compose test verifying that Save stays clickable so tapping
 * it reveals validation errors (including missing destination and errors hidden
 * inside the collapsed Advanced section) instead of silently staying disabled.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class SyncTaskEditScreenComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val taskRepository: SyncTaskRepository = mockk(relaxed = true) {
        coEvery { save(any()) } returns 1L
    }
    private val remoteRepository: RemoteRepository = mockk {
        every { remotes } returns flowOf(
            listOf(Remote(name = SAMPLE_REMOTE, type = "drive")),
        )
    }
    private val scheduler: SyncScheduler = mockk(relaxed = true)

    private fun setContent(
        prefs: AppPreferences = AppPreferences(),
        onBack: () -> Unit = {},
    ): SyncTaskEditViewModel {
        val viewModel = SyncTaskEditViewModel(
            taskRepository,
            remoteRepository,
            scheduler,
            RemoteFolderPickStore(),
            PendingRemoteResult(),
            prefsRepo(prefs),
        )
        composeRule.setContent {
            SyncTaskEditScreen(taskId = 0L, onBack = onBack, viewModel = viewModel)
        }
        return viewModel
    }

    @Test
    fun saveButton_staysEnabled_andClickingOnEmptyFormRevealsErrors() {
        var backedOut = false
        setContent(onBack = { backedOut = true })

        composeRule.onNodeWithText(SAVE_LABEL).assertIsEnabled().performScrollTo().performClick()
        composeRule.waitForIdle()

        assertThat(backedOut).isFalse()
        coVerify(exactly = 0) { taskRepository.save(any()) }
        composeRule.onNodeWithText("Name is required").assertExists()
        composeRule.onNodeWithText("Source path is required").assertExists()
        composeRule.onNodeWithText(DESTINATION_REQUIRED_ERROR).assertExists()
    }

    @Test
    fun saveButton_whenOnlyDestinationMissing_revealsDestinationError() {
        val viewModel = setContent()
        composeRule.onNodeWithText(NAME_FIELD_LABEL).performTextInput(SAMPLE_NAME)
        composeRule.onNodeWithText(SOURCE_FIELD_LABEL).performTextInput(SAMPLE_SOURCE)
        viewModel.update { it.copy(remoteName = SAMPLE_REMOTE, remotePath = "") }

        composeRule.onNodeWithText(SAVE_LABEL).performScrollTo().performClick()
        composeRule.waitForIdle()

        coVerify(exactly = 0) { taskRepository.save(any()) }
        composeRule.onNodeWithText(DESTINATION_REQUIRED_ERROR).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun sourceAndDestinationFields_showRequiredErrorsAfterBlur() {
        setContent()

        composeRule.onNodeWithText(SOURCE_FIELD_LABEL).performClick()
        composeRule.onNodeWithText("Remote path (e.g. /Backup)").performClick()
        composeRule.onNodeWithText(NAME_FIELD_LABEL).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Source path is required").assertExists()
        composeRule.onNodeWithText(DESTINATION_REQUIRED_ERROR).assertExists()
    }

    @Test
    fun saveButton_withInvalidAdvancedField_expandsCollapsedAdvancedSection() {
        val viewModel = setContent(prefs = AppPreferences(showAdvancedOptions = true))
        viewModel.update {
            it.copy(
                name = SAMPLE_NAME,
                sourcePath = SAMPLE_SOURCE,
                remoteName = SAMPLE_REMOTE,
                remotePath = SAMPLE_DEST,
                bwLimitWifi = "not-a-rate!!",
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(BW_WIFI_FIELD_LABEL).assertDoesNotExist()

        composeRule.onNodeWithText(SAVE_LABEL).performScrollTo().performClick()
        composeRule.waitForIdle()

        coVerify(exactly = 0) { taskRepository.save(any()) }
        composeRule.onNodeWithText(BW_WIFI_FIELD_LABEL).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun saveButton_withShowAdvancedOff_keepsAdvancedVisibleWhileFixingError() {
        val viewModel = setContent(prefs = AppPreferences(showAdvancedOptions = false))
        viewModel.update {
            it.copy(
                name = SAMPLE_NAME,
                sourcePath = SAMPLE_SOURCE,
                remoteName = SAMPLE_REMOTE,
                remotePath = SAMPLE_DEST,
                bwLimitWifi = "bad!!",
            )
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(SAVE_LABEL).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(BW_WIFI_FIELD_LABEL).performScrollTo().assertIsDisplayed()

        // Once the user starts typing a valid prefix ("1" on the way to "10M"),
        // the error clears, but Advanced must stay visible until they finish editing.
        viewModel.update { it.copy(bwLimitWifi = "1") }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(BW_WIFI_FIELD_LABEL).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun saveButton_savesAndCallsOnBack_whenAllRequiredFieldsValid() {
        var backedOut = false
        val viewModel = setContent(onBack = { backedOut = true })

        composeRule.onNodeWithText(NAME_FIELD_LABEL).performTextInput(SAMPLE_NAME)
        composeRule.onNodeWithText(SOURCE_FIELD_LABEL).performTextInput(SAMPLE_SOURCE)
        viewModel.update { it.copy(remoteName = SAMPLE_REMOTE, remotePath = SAMPLE_DEST) }

        composeRule.onNodeWithText(SAVE_LABEL).performScrollTo().performClick()
        composeRule.waitForIdle()

        assertThat(backedOut).isTrue()
        coVerify(exactly = 1) { taskRepository.save(any()) }
    }
}

private fun prefsRepo(prefs: AppPreferences = AppPreferences()): PreferencesRepository = mockk(relaxed = true) {
    every { preferences } returns flowOf(prefs)
}
