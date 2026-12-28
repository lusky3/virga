package app.lusk.virga.feature.remotes

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import app.lusk.virga.core.common.model.Remote
import app.lusk.virga.core.common.model.RemoteOption
import app.lusk.virga.core.rclone.PickerEntry
import app.lusk.virga.core.rclone.SetupKind
import app.lusk.virga.core.rclone.oauth.OAuthProviders
import com.github.takahirom.roborazzi.RoborazziRule
import com.github.takahirom.roborazzi.captureRoboImage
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

/**
 * Roborazzi golden-image tests for the Remotes feature. Runs entirely on the JVM
 * via Robolectric; captures PNGs of key Compose screens and compares against
 * committed goldens at `src/test/snapshots/`.
 *
 * Generate / refresh goldens:
 *   ./gradlew :feature:remotes:recordRoborazziDebug
 * Verify against goldens (CI default; fails on visual diff):
 *   ./gradlew :feature:remotes:verifyRoborazziDebug
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h640dp-normal-long-notround-any-420dpi-keyshidden-nonav")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RemotesScreenshotTest {

    @get:Rule
    val composeRule = createComposeRule()

    @get:Rule
    val roborazziRule = RoborazziRule(
        composeRule = composeRule,
        captureRoot = composeRule.onRoot(),
        options = RoborazziRule.Options(
            outputDirectoryPath = "src/test/snapshots",
            // Verify mode is the CI default — fails on pixel diff. Switch to
            // RECORD via -Proborazzi.test.record=true to regenerate goldens.
        ),
    )

    /**
     * Builds a relaxed [RemotesViewModel] mock with the three flows the screen
     * collects ([RemotesViewModel.uiState], [RemotesViewModel.launchUrl],
     * [RemotesViewModel.providers]) and the read-only [RemotesViewModel.oauthProviders]
     * stubbed. Imperative methods (fetchQuota, refresh, …) stay relaxed no-ops, so
     * the render is fully deterministic — no real daemon, network, or quota fetch runs.
     */
    private fun fakeViewModel(uiState: RemotesUiState): RemotesViewModel = mockk(relaxed = true) {
        every { this@mockk.uiState } returns MutableStateFlow(uiState)
        every { launchUrl } returns MutableStateFlow(null)
        // null providers → screen keeps the freeform fallback path; deterministic.
        every { providers } returns MutableStateFlow(null)
        every { oauthProviders } returns OAuthProviders.All
        every { pickerEntries() } returns null
    }

    @Test
    fun remotesScreen_populated() {
        val vm = fakeViewModel(
            RemotesUiState(
                remotes = listOf(
                    Remote(name = "gdrive", type = "drive"),
                    Remote(name = "backblaze", type = "b2"),
                ),
            ),
        )
        composeRule.setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        RemotesScreen(onOpenBrowser = {}, viewModel = vm)
                    }
                }
            }
        }
        composeRule.onRoot().captureRoboImage()
    }

    @Test
    fun remotesScreen_empty() {
        val vm = fakeViewModel(RemotesUiState(remotes = emptyList()))
        composeRule.setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        RemotesScreen(onOpenBrowser = {}, viewModel = vm)
                    }
                }
            }
        }
        composeRule.onRoot().captureRoboImage()
    }

    @Test
    fun remotesScreen_oauthInProgress_showsCancelDialog_andInvokesCancel() {
        // A dismissed Custom Tab leaves oauthInProgress=true with no redirect; the
        // modal must render with a reachable Cancel that routes to cancelOAuth().
        val vm = fakeViewModel(RemotesUiState(oauthInProgress = true))
        composeRule.setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        RemotesScreen(onOpenBrowser = {}, viewModel = vm)
                    }
                }
            }
        }
        composeRule.onNodeWithText("Completing sign-in…").assertIsDisplayed()
        composeRule.onNodeWithText("Cancel sign-in").assertIsDisplayed()
        composeRule.onNodeWithText("Cancel sign-in").performClick()
        verify { vm.cancelOAuth() }
    }

    @Test
    fun providerPicker_default() {
        val entries = listOf(
            PickerEntry(type = "drive", description = "Google Drive"),
            PickerEntry(type = "s3", description = "Amazon S3 / compatible"),
            PickerEntry(type = "b2", description = "Backblaze B2"),
            PickerEntry(type = "sftp", description = "SFTP"),
            PickerEntry(type = "crypt", description = "Encrypted (wrapper)"),
        )
        val setupKindFor: (String) -> SetupKind = { type ->
            when (type) {
                "drive" -> SetupKind.OAuth(bundled = true)
                "crypt" -> SetupKind.Wrapper
                else -> SetupKind.Credential
            }
        }
        composeRule.setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        ProviderPicker(
                            state = ProviderPickerState(
                                entries = entries,
                                setupKindFor = setupKindFor,
                            ),
                            onSelect = {},
                        )
                    }
                }
            }
        }
        composeRule.onRoot().captureRoboImage()
    }

    @Test
    fun remoteCard_connectivityFailure() {
        composeRule.setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        RemoteCard(
                            remote = Remote(name = "gdrive", type = "drive"),
                            onOpenBrowser = {},
                            onCreateTask = {},
                            onDelete = {},
                            onTestConnectivity = {},
                            connectivity = ConnectivityResult.FAILURE,
                            connectivityTesting = false,
                        )
                    }
                }
            }
        }
        composeRule.onRoot().captureRoboImage()
    }

    @Test
    fun remoteCard_connectivityTesting() {
        composeRule.setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        RemoteCard(
                            remote = Remote(name = "backblaze", type = "b2"),
                            onOpenBrowser = {},
                            onCreateTask = {},
                            onDelete = {},
                            onTestConnectivity = {},
                            connectivity = null,
                            connectivityTesting = true,
                        )
                    }
                }
            }
        }
        composeRule.onRoot().captureRoboImage()
    }

    @Test
    fun addRemoteDialog_editMode() {
        val editMode = EditModeState(
            remoteName = "mysftp",
            remoteType = "sftp",
            loadedParams = mapOf("type" to "sftp", "host" to "example.com", "user" to "alice", "pass" to "XXXX"),
            passwordKeys = setOf("pass"),
        )
        composeRule.setContent {
            MaterialTheme {
                Surface(Modifier.fillMaxSize()) {
                    Box(Modifier.fillMaxSize()) {
                        AddRemoteDialog(
                            state = AddRemoteDialogState(
                                editMode = editMode,
                                oauthProviders = emptyList(),
                                error = null,
                                customClientIds = emptyMap(),
                                providersLoaded = listOf(),
                            ),
                            callbacks = AddRemoteDialogCallbacks(
                                onEnsureProviders = {},
                                allOptionsForBackend = { type ->
                                    if (type == "sftp") listOf(
                                        RemoteOption("host", "Host", "string", false, false, null, emptyList(), false),
                                        RemoteOption("user", "Username", "string", false, false, null, emptyList(), false),
                                        RemoteOption("pass", "Password", "string", false, true, null, emptyList(), false),
                                    ) else null
                                },
                                onDismiss = {},
                                onEditConfirm = {},
                                onManualConfirm = { _, _, _ -> },
                                onOAuth = { _, _ -> },
                                onSaveClientId = { _, _ -> },
                                onClearClientId = {},
                            ),
                        )
                    }
                }
            }
        }
        composeRule.onRoot().captureRoboImage()
    }

    /**
     * Golden of [RenameRemoteDialog].
     *
     * Uses the standalone-lambda form of [captureRoboImage] to avoid the
     * AlertDialog + OutlinedTextField cursor-blink loop that blocks
     * [waitForIdle] under Robolectric (see ConfigTransferDialogsTest for the
     * full explanation). The Roborazzi pipeline renders the composable directly
     * without registering an Espresso idling resource.
     */
    @Test
    fun renameRemoteDialog_default() {
        captureRoboImage(
            filePath = "src/test/snapshots/" +
                "app.lusk.virga.feature.remotes.RemotesScreenshotTest." +
                "renameRemoteDialog_default.png",
        ) {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    RenameRemoteDialog(
                        oldName = "gdrive",
                        inFlight = false,
                        onConfirm = { _, _ -> },
                        onDismiss = {},
                    )
                }
            }
        }
    }

    @Test
    fun credentialForm_typedFields() {
        val options = listOf(
            RemoteOption(
                name = "account",
                help = "Account ID or Application Key ID.",
                type = "string",
                required = true,
                isPassword = false,
                default = null,
                examples = emptyList(),
                advanced = false,
            ),
            RemoteOption(
                name = "key",
                help = "Application Key.",
                type = "string",
                required = true,
                isPassword = true,
                default = null,
                examples = emptyList(),
                advanced = false,
            ),
        )
        composeRule.setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        CredentialFormSection(
                            state = CredentialFormState(
                                draft = AddRemoteDraft(name = "backblaze", type = "b2"),
                                nameUsable = true,
                                isOAuthByok = false,
                                isCrypt = false,
                                usePicker = true,
                                schemaOptions = options,
                                typedValues = mutableMapOf(
                                    "account" to "0012ab34cd56",
                                    "key" to "K001xxxxxxxxxxxxxxxx",
                                ),
                                oauthProviders = OAuthProviders.All,
                                customClientIds = emptyMap(),
                                existingRemotes = emptyList(),
                                error = null,
                                oauthInProgress = false,
                                daemonOAuthTokenPrompt = null,
                                daemonOAuthFieldPrompt = null,
                            ),
                            callbacks = CredentialFormCallbacks(
                                onUpdateDraft = {},
                                onEnsureProviders = {},
                                onBack = {},
                                onDismiss = {},
                                onOAuth = { _, _ -> },
                                onManualConfirm = { _, _, _ -> },
                                onCryptConfirm = { _, _, _, _, _ -> },
                                onDaemonOAuth = { _, _, _, _ -> },
                                onSubmitDaemonOAuthToken = {},
                                onSubmitDaemonOAuthFieldAnswer = {},
                                onCancelDaemonOAuth = {},
                                onSaveClientId = { _, _ -> },
                                onClearClientId = {},
                            ),
                        )
                    }
                }
            }
        }
        composeRule.onRoot().captureRoboImage()
    }
}
