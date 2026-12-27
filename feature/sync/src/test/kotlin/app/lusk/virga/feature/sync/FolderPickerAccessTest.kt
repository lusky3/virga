package app.lusk.virga.feature.sync

import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.app.ActivityOptionsCompat
import app.lusk.virga.core.common.model.Remote
import app.lusk.virga.core.data.PendingRemoteResult
import app.lusk.virga.core.data.RemoteFolderPickStore
import app.lusk.virga.core.data.RemoteRepository
import app.lusk.virga.core.data.SyncTaskRepository
import app.lusk.virga.core.datastore.AppPreferences
import app.lusk.virga.core.datastore.PreferencesRepository
import app.lusk.virga.sync.SyncScheduler
import com.google.common.truth.Truth.assertThat
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import java.io.File

private const val EXTERNAL_STORAGE_AUTHORITY = "com.android.externalstorage.documents"
private const val SAMPLE_DOC_ID = "primary:Backups/Photos"
private const val MISSING_DOC_ID = "primary:Missing/Folder"
private const val SAMPLE_SUBDIR = "Backups/Photos"
private const val CHOOSE_FOLDER_LABEL = "Choose folder"
private const val SELECT_FOLDER_LABEL = "Select this folder"
private const val TEST_REMOTE_NAME = "gdrive"

/** Robolectric shadow simulating Android 11+ with MANAGE_EXTERNAL_STORAGE granted. */
@Implements(Environment::class)
class ShadowEnvAllFilesGranted : org.robolectric.shadows.ShadowEnvironment() {
    companion object {
        @JvmStatic
        @Implementation
        fun isExternalStorageManager(): Boolean = true
    }
}

/** Robolectric shadow simulating Android 11+ without MANAGE_EXTERNAL_STORAGE (e.g. Play build). */
@Implements(Environment::class)
class ShadowEnvAllFilesDenied : org.robolectric.shadows.ShadowEnvironment() {
    companion object {
        @JvmStatic
        @Implementation
        fun isExternalStorageManager(): Boolean = false
    }
}

/** Robolectric shadow allowing a test to flip all-files access before dispatching a picker result. */
@Implements(Environment::class)
class ShadowEnvToggleableAllFiles : org.robolectric.shadows.ShadowEnvironment() {
    companion object {
        @Volatile
        var granted: Boolean = false

        @JvmStatic
        @Implementation
        fun isExternalStorageManager(): Boolean = granted
    }
}

private fun sampleTreeUri(docId: String = SAMPLE_DOC_ID): Uri =
    DocumentsContract.buildTreeDocumentUri(EXTERNAL_STORAGE_AUTHORITY, docId)

private fun fakeTreePickerOwner(
    resultUri: Uri?,
    onBeforeDispatch: () -> Unit = {},
): ActivityResultRegistryOwner =
    object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int,
                contract: ActivityResultContract<I, O>,
                input: I,
                options: ActivityOptionsCompat?,
            ) {
                onBeforeDispatch()
                dispatchResult(requestCode, resultUri)
            }
        }
    }

private fun fakeRemoteRepo(): RemoteRepository = mockk {
    every { remotes } returns flowOf(listOf(Remote(name = TEST_REMOTE_NAME, type = "drive")))
}

private fun fakePrefsRepo(): PreferencesRepository = mockk(relaxed = true) {
    every { preferences } returns flowOf(AppPreferences())
}

private fun createEditViewModel(): SyncTaskEditViewModel = SyncTaskEditViewModel(
    taskRepository = mockk<SyncTaskRepository>(relaxed = true),
    remoteRepository = fakeRemoteRepo(),
    scheduler = mockk<SyncScheduler>(relaxed = true),
    folderPickStore = RemoteFolderPickStore(),
    pendingRemoteResult = PendingRemoteResult(),
    preferences = fakePrefsRepo(),
)

private fun createWizardViewModelAtSource(): FirstSyncWizardViewModel =
    FirstSyncWizardViewModel(
        taskRepository = mockk<SyncTaskRepository>(relaxed = true),
        remoteRepository = fakeRemoteRepo(),
        scheduler = mockk<SyncScheduler>(relaxed = true),
        pendingRemoteResult = PendingRemoteResult(),
        folderPickStore = RemoteFolderPickStore(),
    ).apply {
        goNext()
        selectRemote(TEST_REMOTE_NAME)
        goNext()
    }

/**
 * Verifies folder-picker all-files-access gating across Android 10 (API 29) and
 * Android 11+ (API 30+).
 *
 * On API 29 there is no shadow for `Environment.isExternalStorageManager()`, so any
 * unguarded call throws `NoSuchMethodError`, matching real Android 8 to 10 devices.
 */
@RunWith(RobolectricTestRunner::class)
class FolderPickerAccessTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    @Config(sdk = [29])
    fun `hasAllFilesAccess is false and resolvePickedTreeUri returns content URI on API 29`() {
        File(Environment.getExternalStorageDirectory(), SAMPLE_SUBDIR).mkdirs()
        val uri = sampleTreeUri()

        assertThat(hasAllFilesAccess()).isFalse()
        assertThat(resolvePickedTreeUri(uri)).isEqualTo(uri.toString())
    }

    @Test
    @Config(sdk = [30], shadows = [ShadowEnvAllFilesDenied::class])
    fun `resolvePickedTreeUri returns content URI on API 30 without all-files access`() {
        File(Environment.getExternalStorageDirectory(), SAMPLE_SUBDIR).mkdirs()
        val uri = sampleTreeUri()

        assertThat(resolvePickedTreeUri(uri)).isEqualTo(uri.toString())
    }

    @Test
    @Config(sdk = [30], shadows = [ShadowEnvAllFilesGranted::class])
    fun `resolvePickedTreeUri resolves real path or null on API 30 with all-files access`() {
        val dir = File(Environment.getExternalStorageDirectory(), SAMPLE_SUBDIR).apply { mkdirs() }

        assertThat(resolvePickedTreeUri(sampleTreeUri())).isEqualTo(dir.canonicalPath)
        assertThat(resolvePickedTreeUri(sampleTreeUri(MISSING_DOC_ID))).isNull()
    }

    @Test
    @Config(sdk = [29])
    fun `SyncTaskEditScreen folder picker stores content URI on API 29 without crashing`() {
        val uri = sampleTreeUri()
        val viewModel = createEditViewModel()
        composeRule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides fakeTreePickerOwner(uri)) {
                SyncTaskEditScreen(taskId = 0L, onBack = {}, viewModel = viewModel)
            }
        }

        composeRule.onNodeWithText(CHOOSE_FOLDER_LABEL).performScrollTo().performClick()
        composeRule.waitForIdle()

        assertThat(viewModel.form.value.sourcePath).isEqualTo(uri.toString())
    }

    @Test
    @Config(sdk = [29])
    fun `FirstSyncWizardScreen folder picker stores content URI on API 29 without crashing`() {
        val uri = sampleTreeUri()
        val viewModel = createWizardViewModelAtSource()
        composeRule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides fakeTreePickerOwner(uri)) {
                FirstSyncWizardScreen(
                    onBack = {},
                    onAddRemote = {},
                    onFinished = {},
                    viewModel = viewModel,
                )
            }
        }

        composeRule.onNodeWithText(CHOOSE_FOLDER_LABEL).performScrollTo().performClick()
        composeRule.waitForIdle()

        assertThat(viewModel.state.value.sourcePath).isEqualTo(uri.toString())
    }

    @Test
    @Config(sdk = [30], shadows = [ShadowEnvAllFilesGranted::class])
    fun `SyncTaskEditScreen opens local folder picker on API 30 with all-files access`() {
        val viewModel = createEditViewModel()
        composeRule.setContent {
            SyncTaskEditScreen(taskId = 0L, onBack = {}, viewModel = viewModel)
        }

        composeRule.onNodeWithText(CHOOSE_FOLDER_LABEL).performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(SELECT_FOLDER_LABEL).assertIsDisplayed()
    }

    @Test
    @Config(sdk = [30], shadows = [ShadowEnvAllFilesGranted::class])
    fun `FirstSyncWizardScreen opens local folder picker on API 30 with all-files access`() {
        val viewModel = createWizardViewModelAtSource()
        composeRule.setContent {
            FirstSyncWizardScreen(
                onBack = {},
                onAddRemote = {},
                onFinished = {},
                viewModel = viewModel,
            )
        }

        composeRule.onNodeWithText(CHOOSE_FOLDER_LABEL).performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(SELECT_FOLDER_LABEL).assertIsDisplayed()
    }

    @Test
    @Config(sdk = [30], shadows = [ShadowEnvToggleableAllFiles::class])
    fun `SyncTaskEditScreen leaves path empty when picked folder is unresolvable on API 30`() {
        ShadowEnvToggleableAllFiles.granted = false
        val uri = sampleTreeUri(MISSING_DOC_ID)
        val viewModel = createEditViewModel()
        val owner = fakeTreePickerOwner(uri) { ShadowEnvToggleableAllFiles.granted = true }
        composeRule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                SyncTaskEditScreen(taskId = 0L, onBack = {}, viewModel = viewModel)
            }
        }

        composeRule.onNodeWithText(CHOOSE_FOLDER_LABEL).performScrollTo().performClick()
        composeRule.waitForIdle()

        assertThat(viewModel.form.value.sourcePath).isEmpty()
    }

    @Test
    @Config(sdk = [30], shadows = [ShadowEnvToggleableAllFiles::class])
    fun `FirstSyncWizardScreen falls back to content URI when picked folder is unresolvable on API 30`() {
        ShadowEnvToggleableAllFiles.granted = false
        val uri = sampleTreeUri(MISSING_DOC_ID)
        val viewModel = createWizardViewModelAtSource()
        val owner = fakeTreePickerOwner(uri) { ShadowEnvToggleableAllFiles.granted = true }
        composeRule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                FirstSyncWizardScreen(
                    onBack = {},
                    onAddRemote = {},
                    onFinished = {},
                    viewModel = viewModel,
                )
            }
        }

        composeRule.onNodeWithText(CHOOSE_FOLDER_LABEL).performScrollTo().performClick()
        composeRule.waitForIdle()

        assertThat(viewModel.state.value.sourcePath).isEqualTo(uri.toString())
    }
}
