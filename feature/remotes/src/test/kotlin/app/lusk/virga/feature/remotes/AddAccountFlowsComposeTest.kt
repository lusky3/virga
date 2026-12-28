package app.lusk.virga.feature.remotes

import android.content.Context
import android.os.Bundle
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.text.AnnotatedString
import app.lusk.virga.core.common.dispatchers.DispatcherProvider
import app.lusk.virga.core.common.model.Remote
import app.lusk.virga.core.common.model.RemoteOption
import app.lusk.virga.core.common.model.RemoteProvider
import app.lusk.virga.core.data.PendingRemoteResult
import app.lusk.virga.core.data.RemoteRepository
import app.lusk.virga.core.datastore.OAuthKeyStore
import app.lusk.virga.core.rclone.api.RcApiClient
import app.lusk.virga.core.rclone.oauth.OAuthConfig
import app.lusk.virga.core.rclone.oauth.OAuthProviders
import app.lusk.virga.core.rclone.oauth.OAuthStore
import com.google.common.truth.Truth.assertThat
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Robolectric Compose tests for LUS-75:
 *  - F-Droid blank config routes Google Drive / OneDrive / Dropbox to DaemonOAuthForm
 *  - BYO keys section is reachable from the provider picker even when built-in keys exist
 *  - AddRemoteScreen stays open when existing accounts load late, shows field prompts,
 *    errors, and cancel-sign-in, and closes only when an account is added or dismissed
 *  - Rotation (full Compose tree recreation with the same ViewModel) keeps the sheet
 *    open with typed values intact
 *  - No sensitive field value ever enters Android saved instance state
 *  - Edit mode never pre-fills fields marked `sensitive`
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h640dp-normal-long-notround-any-420dpi-keyshidden-nonav")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AddAccountFlowsComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun opt(
        name: String,
        isPassword: Boolean = false,
        sensitive: Boolean = false,
    ) = RemoteOption(
        name = name,
        help = "",
        type = "string",
        required = false,
        isPassword = isPassword,
        default = null,
        examples = emptyList(),
        advanced = false,
        sensitive = sensitive,
    )

    private fun sampleProviders(): List<RemoteProvider> = listOf(
        RemoteProvider("drive", "Google Drive", listOf(opt("client_id"), opt("token"))),
        RemoteProvider("onedrive", "Microsoft OneDrive", listOf(opt("client_id"), opt("token"))),
        RemoteProvider("dropbox", "Dropbox", listOf(opt("client_id"), opt("token"))),
        RemoteProvider("s3", "Amazon S3", listOf(opt("access_key_id"), opt("secret_access_key", sensitive = true))),
        RemoteProvider("sftp", "SFTP", listOf(opt("host"), opt("pass", isPassword = true))),
        RemoteProvider("crypt", "Encrypt/Decrypt", listOf(opt("remote"))),
    )

    private fun realViewModel(
        remotesFlow: MutableStateFlow<List<Remote>> = MutableStateFlow(emptyList()),
        oauthConfig: OAuthConfig = OAuthConfig(
            defaultRedirectUri = "https://lusk.app/virga/oauth/callback",
            clientIds = mapOf(
                OAuthProviders.GoogleDrive.id to "",
                OAuthProviders.OneDrive.id to "",
                OAuthProviders.Dropbox.id to "",
            ),
        ),
        providers: List<RemoteProvider> = sampleProviders(),
    ): RemotesViewModel {
        val repo: RemoteRepository = mockk(relaxed = true) {
            every { remotes } returns remotesFlow
            coEvery { this@mockk.providers() } returns providers
            coEvery { refresh() } returns Result.success(Unit)
            coEvery { addRemote(any(), any(), any(), any()) } returns Result.success(Unit)
            coEvery { testConnectivity(any()) } returns Result.success(Unit)
        }
        val keyStore: OAuthKeyStore = mockk(relaxed = true) {
            every { clientIds } returns MutableStateFlow(emptyMap())
            coEvery { clientId(any()) } returns null
        }
        val context: Context = mockk(relaxed = true) {
            every { getString(any()) } returns "msg"
            every { getString(any(), *anyVararg()) } returns "msg"
        }
        val dispatchers = object : DispatcherProvider {
            override val main = Dispatchers.Main
            override val default = Dispatchers.Main
            override val io = Dispatchers.Main
        }
        return RemotesViewModel(
            context = context,
            repository = repo,
            oauthConfig = oauthConfig,
            oauthStore = OAuthStore(),
            tokenExchanger = mockk(relaxed = true),
            oauthKeyStore = keyStore,
            apiClient = mockk<RcApiClient>(relaxed = true),
            dispatchers = dispatchers,
            pendingRemoteResult = PendingRemoteResult(),
        )
    }

    // --- AddRemoteScreen late-loaded accounts & parity ---------------------------

    @Test
    fun addRemoteScreen_lateLoadedExistingAccounts_doesNotCloseScreen() {
        val remotesFlow = MutableStateFlow<List<Remote>>(emptyList())
        val vm = realViewModel(remotesFlow = remotesFlow)
        var doneCount = 0

        composeRule.setContent {
            MaterialTheme {
                AddRemoteScreen(onDone = { doneCount++ }, viewModel = vm)
            }
        }
        composeRule.waitForIdle()

        // Existing accounts arrive after initial composition (0 -> 2).
        remotesFlow.value = listOf(
            Remote("existing-drive", "drive"),
            Remote("existing-s3", "s3"),
        )
        composeRule.waitForIdle()

        assertThat(doneCount).isEqualTo(0)
        composeRule.onNodeWithText("Add cloud account").assertIsDisplayed()

        // Actually adding a new account closes AddRemoteScreen exactly once.
        vm.addRemote("newly-added", "s3", emptyMap()) { _, _ -> }
        composeRule.waitForIdle()
        assertThat(doneCount).isEqualTo(1)
    }

    @Test
    fun addRemoteScreen_supportsFieldPromptErrorsAndCancelSignIn() {
        val stateFlow = MutableStateFlow(
            RemotesUiState(
                addDraft = AddRemoteDraft(
                    step = AddStep.CredentialForm("onedrive", "Microsoft OneDrive", isOAuthByok = true),
                    name = "work-od",
                    type = "onedrive",
                ),
                oauthInProgress = true,
                daemonOAuthFieldPrompt = DaemonOAuthFieldPrompt(
                    optionName = "config_driveid",
                    label = "Drive ID",
                    help = "Select your drive",
                    examples = listOf("EXAMPLE_DRIVE_1"),
                ),
            ),
        )
        val vm: RemotesViewModel = mockk(relaxed = true) {
            every { uiState } returns stateFlow
            every { launchUrl } returns MutableStateFlow(null)
            every { providers } returns MutableStateFlow(sampleProviders())
            every { oauthProviders } returns OAuthProviders.All
            every { pickerEntries() } returns emptyList()
            every { updateAddDraft(any()) } answers {
                val transform = firstArg<(AddRemoteDraft) -> AddRemoteDraft>()
                stateFlow.value = stateFlow.value.copy(addDraft = transform(stateFlow.value.addDraft))
            }
            every { clearMessage() } answers {
                stateFlow.value = stateFlow.value.copy(message = null)
            }
        }

        composeRule.setContent {
            MaterialTheme { AddRemoteScreen(onDone = {}, viewModel = vm) }
        }
        composeRule.waitForIdle()

        // Field prompt is rendered and submits through the ViewModel.
        composeRule.onNodeWithText("Select your drive").assertIsDisplayed()
        composeRule.onNodeWithText("EXAMPLE_DRIVE_1").performClick()
        composeRule.onNodeWithText("Submit").performClick()
        verify { vm.submitDaemonOAuthFieldAnswer("EXAMPLE_DRIVE_1") }

        // Clearing the field prompt while oauthInProgress=true surfaces Cancel sign-in.
        stateFlow.value = stateFlow.value.copy(
            daemonOAuthFieldPrompt = null,
            message = "Sign-in failed: example error",
        )
        composeRule.waitForIdle()

        // Error snackbar stays visible even after clearMessage() resets state.message to null.
        composeRule.onNodeWithText("Sign-in failed: example error").assertIsDisplayed()
        composeRule.onNodeWithText("Completing sign-in…").assertIsDisplayed()
        composeRule.onNodeWithText("Cancel sign-in").performClick()
        verify { vm.cancelOAuth() }
        verify { vm.clearMessage() }
    }

    // --- F-Droid blank config & BYO keys in picker -------------------------------

    @Test
    fun fdroidBlankConfig_pickingGoogleDriveOpensDaemonOAuthForm() {
        val vm = realViewModel()

        composeRule.setContent {
            MaterialTheme { AddRemoteScreen(onDone = {}, viewModel = vm) }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Name").performTextInput("fdroid-drive")
        composeRule.onNodeWithText("Google Drive").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Connect to Google Drive").assertIsDisplayed()
        composeRule.onNodeWithText("Client ID (optional)").assertIsDisplayed()
        composeRule.onNodeWithText("Connect").assertIsDisplayed()
    }

    @Test
    fun pickerStep_exposesByoKeysSection_evenWhenBuiltInClientIdsExist() {
        val vm = realViewModel(
            oauthConfig = OAuthConfig(
                defaultRedirectUri = "https://lusk.app/virga/oauth/callback",
                clientIds = mapOf(
                    OAuthProviders.GoogleDrive.id to "EXAMPLE_BUILTIN_GDRIVE",
                    OAuthProviders.OneDrive.id to "EXAMPLE_BUILTIN_ONEDRIVE",
                    OAuthProviders.Dropbox.id to "EXAMPLE_BUILTIN_DROPBOX",
                ),
            ),
        )

        composeRule.setContent {
            MaterialTheme { AddRemoteScreen(onDone = {}, viewModel = vm) }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Use your own keys (recommended for regular use)")
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Your client ID").assertIsDisplayed()
    }

    // --- Rotation preserves open sheet & typed contents --------------------------

    @Test
    fun rotation_keepsAddRemoteSheetOpenWithTypedContents() {
        val vm = realViewModel()
        var rotationCount by mutableIntStateOf(0)

        composeRule.setContent {
            MaterialTheme {
                Surface(Modifier.fillMaxSize()) {
                    Box(Modifier.fillMaxSize()) {
                        // key(rotationCount) tears down and recreates the whole Compose
                        // hierarchy while keeping the same ViewModel — matching rotation.
                        key(rotationCount) {
                            RemotesScreen(onOpenBrowser = {}, viewModel = vm)
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Add a cloud account").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Name").performTextInput("my-sftp")
        composeRule.waitForIdle()
        composeRule.onNodeWithText("SFTP").performClick()
        composeRule.waitForIdle()
        assertThat(vm.uiState.value.addDraft.type).isEqualTo("sftp")

        composeRule.onNodeWithText("host").performScrollTo().requestFocus()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("host").assertIsFocused()
        composeRule.onNodeWithText("host").performTextInput("files.example.org")
        composeRule.waitForIdle()
        assertThat(vm.uiState.value.addDraft.typedValues["host"]).isEqualTo("files.example.org")

        composeRule.onNodeWithText("pass").performScrollTo().requestFocus()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("pass").assertIsFocused()
        assertThat(vm.uiState.value.addDraft.typedValues["host"]).isEqualTo("files.example.org")
        composeRule.onNodeWithText("pass").performSemanticsAction(SemanticsActions.SetText) {
            it(AnnotatedString("EXAMPLE_CRED_ROTATE"))
        }
        composeRule.waitForIdle()

        assertThat(vm.uiState.value.addDraft.name).isEqualTo("my-sftp")
        assertThat(vm.uiState.value.addDraft.typedValues["pass"]).isEqualTo("EXAMPLE_CRED_ROTATE")
        assertThat(vm.uiState.value.addDraft.typedValues["host"]).isEqualTo("files.example.org")

        // Simulate device rotation.
        rotationCount++
        composeRule.waitForIdle()

        assertThat(vm.uiState.value.addSheetOpen).isTrue()
        assertThat(vm.uiState.value.addDraft.name).isEqualTo("my-sftp")
        assertThat(vm.uiState.value.addDraft.typedValues["host"]).isEqualTo("files.example.org")
        assertThat(vm.uiState.value.addDraft.typedValues["pass"]).isEqualTo("EXAMPLE_CRED_ROTATE")
        composeRule.onNodeWithText("Create").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("my-sftp").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("files.example.org").performScrollTo().assertIsDisplayed()
    }

    // --- Saved state must never receive any secret field -------------------------

    @Test
    fun savedInstanceState_neverContainsAnySensitiveFieldValue() {
        val registry = SaveableStateRegistry(restoredValues = null) { true }
        val sentinels = listOf(
            "EXAMPLE_CRED_TYPED",
            "EXAMPLE_SENSITIVE_S3",
            "EXAMPLE_CRYPT_VAL",
            "EXAMPLE_SALT_VAL",
            "EXAMPLE_FREEFORM_VAL",
            "EXAMPLE_DAEMON_KEY",
            "EXAMPLE_DAEMON_TOKEN",
            "EXAMPLE_FIELD_VAL",
            "EXAMPLE_BYO_KEY",
            "EXAMPLE_EDIT_VAL",
        )
        val vm = realViewModel(
            remotesFlow = MutableStateFlow(listOf(Remote("base", "drive"))),
        )
        vm.openAddSheet()
        vm.updateAddDraft { populatedSensitiveDraft(sentinels) }
        vm.updateEditDraft { it.copy(values = mapOf("secret_access_key" to sentinels[9])) }

        composeRule.setContent {
            CompositionLocalProvider(LocalSaveableStateRegistry provides registry) {
                MaterialTheme { AddRemoteScreen(onDone = {}, viewModel = vm) }
            }
        }
        composeRule.waitForIdle()

        val typedSentinel = "EXAMPLE_TYPED_LIVE_KEY"
        composeRule.onNodeWithText("Client Secret (optional)").performTextInput(typedSentinel)
        composeRule.waitForIdle()

        val flattened = flattenSavedState(registry.performSave())
        (sentinels + typedSentinel).forEach { value ->
            assertThat(flattened).doesNotContain(value)
        }
    }

    private fun populatedSensitiveDraft(sentinels: List<String>): AddRemoteDraft = AddRemoteDraft(
        step = AddStep.CredentialForm("drive", "Google Drive", isOAuthByok = true),
        name = "my-account",
        type = "drive",
        params = "key=${sentinels[4]}",
        typedValues = mapOf("pass" to sentinels[0], "secret_access_key" to sentinels[1]),
        cryptBaseRemote = "base",
        cryptPass = sentinels[2],
        cryptSalt = sentinels[3],
        daemon = DaemonOAuthDraft(
            clientId = "EXAMPLE_CLIENT_ID",
            clientKey = sentinels[5],
            token = sentinels[6],
            fieldAnswer = sentinels[7],
        ),
        byo = ByoKeysDraft(
            expanded = true,
            selectedProviderId = OAuthProviders.GoogleDrive.id,
            clientId = "EXAMPLE_BYO_ID",
            clientKey = sentinels[8],
        ),
    )

    // --- Edit mode excludes sensitive fields (not just isPassword) ---------------

    @Test
    fun editMode_doesNotPrefillSensitiveField_andOmitsItOnSave() {
        val editMode = EditModeState(
            remoteName = "mys3",
            remoteType = "s3",
            loadedParams = mapOf(
                "type" to "s3",
                "access_key_id" to "EXAMPLE_AK_VISIBLE",
                "secret_access_key" to "EXAMPLE_SENSITIVE_HIDDEN",
            ),
            // Empty here to prove AddRemoteDialog's own reactive filter catches `sensitive`.
            passwordKeys = emptySet(),
        )
        var submitted: Map<String, String>? = null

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
                                providersLoaded = sampleProviders(),
                            ),
                            callbacks = AddRemoteDialogCallbacks(
                                onEnsureProviders = {},
                                allOptionsForBackend = { type ->
                                    sampleProviders().firstOrNull { it.name == type }?.options
                                },
                                onDismiss = {},
                                onEditConfirm = { submitted = it },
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
        composeRule.waitForIdle()

        composeRule.onNodeWithText("EXAMPLE_AK_VISIBLE").assertIsDisplayed()
        composeRule.onNodeWithText("EXAMPLE_SENSITIVE_HIDDEN").assertDoesNotExist()
        composeRule.onNodeWithText("Leave blank to keep current").assertIsDisplayed()

        composeRule.onNodeWithText("Save").performClick()
        composeRule.waitForIdle()

        assertThat(submitted).containsEntry("access_key_id", "EXAMPLE_AK_VISIBLE")
        assertThat(submitted).doesNotContainKey("secret_access_key")
    }

    private fun flattenSavedState(value: Any?): String {
        val sb = StringBuilder()
        appendValue(value, sb)
        return sb.toString()
    }

    private fun appendValue(value: Any?, sb: StringBuilder) {
        when (value) {
            null -> Unit
            is Map<*, *> -> value.forEach { (k, v) -> appendValue(k, sb); appendValue(v, sb) }
            is Iterable<*> -> value.forEach { appendValue(it, sb) }
            is Array<*> -> value.forEach { appendValue(it, sb) }
            is Bundle -> value.keySet().forEach { k ->
                sb.append(k)
                @Suppress("DEPRECATION")
                appendValue(value.get(k), sb)
            }
            else -> sb.append(value.toString()).append('\n')
        }
    }
}
