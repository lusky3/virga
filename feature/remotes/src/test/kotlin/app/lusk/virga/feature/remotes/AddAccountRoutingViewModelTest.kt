package app.lusk.virga.feature.remotes

import android.content.Context
import app.lusk.virga.core.common.dispatchers.DispatcherProvider
import app.lusk.virga.core.common.model.Remote
import app.lusk.virga.core.common.model.RemoteOption
import app.lusk.virga.core.common.model.RemoteProvider
import app.lusk.virga.core.data.PendingRemoteResult
import app.lusk.virga.core.data.RemoteRepository
import app.lusk.virga.core.datastore.OAuthKeyStore
import app.lusk.virga.core.rclone.RcloneDaemon
import app.lusk.virga.core.rclone.SetupKind
import app.lusk.virga.core.rclone.api.RcApiClient
import app.lusk.virga.core.rclone.oauth.DaemonOAuthOrchestrator
import app.lusk.virga.core.rclone.oauth.OAuthConfig
import app.lusk.virga.core.rclone.oauth.OAuthProviders
import app.lusk.virga.core.rclone.oauth.OAuthResult
import app.lusk.virga.core.rclone.oauth.OAuthStore
import app.lusk.virga.core.rclone.oauth.OAuthTokenExchanger
import com.google.common.truth.Truth.assertThat
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension

@OptIn(ExperimentalCoroutinesApi::class)
class AddAccountRoutingViewModelTest {

    @JvmField
    @RegisterExtension
    val mainDispatcher = MainDispatcherExtension()

    private val remotesFlow = MutableStateFlow<List<Remote>>(emptyList())
    private val savedClientIds = MutableStateFlow<Map<String, String>>(emptyMap())

    private val repository: RemoteRepository = mockk(relaxed = true) {
        every { remotes } returns remotesFlow
    }
    private val tokenExchanger: OAuthTokenExchanger = mockk(relaxed = true)
    private val store = OAuthStore()
    private val keyStore: OAuthKeyStore = mockk(relaxed = true) {
        every { clientIds } returns savedClientIds
        coEvery { clientId(any()) } answers { savedClientIds.value[firstArg()] }
    }
    private val apiClient: RcApiClient = mockk(relaxed = true)
    private val context: Context = mockk(relaxed = true) {
        every { getString(any()) } returns "msg"
        every { getString(any(), *anyVararg()) } returns "msg"
    }
    private val testDispatchers = object : DispatcherProvider {
        override val main = mainDispatcher.dispatcher
        override val default = mainDispatcher.dispatcher
        override val io = mainDispatcher.dispatcher
    }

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
        RemoteProvider("box", "Box", listOf(opt("client_id"), opt("token"))),
        RemoteProvider("s3", "Amazon S3", listOf(opt("access_key_id"), opt("secret_access_key", sensitive = true))),
        RemoteProvider("crypt", "Encrypt/Decrypt", listOf(opt("remote"))),
    )

    private fun fdroidBlankConfig() = OAuthConfig(
        defaultRedirectUri = "https://lusk.app/virga/oauth/callback",
        clientIds = mapOf(
            OAuthProviders.GoogleDrive.id to "",
            OAuthProviders.OneDrive.id to "",
            OAuthProviders.Dropbox.id to "",
        ),
    )

    private fun builtInConfig() = OAuthConfig(
        defaultRedirectUri = "https://lusk.app/virga/oauth/callback",
        clientIds = mapOf(
            OAuthProviders.GoogleDrive.id to "EXAMPLE_BUILTIN_GDRIVE_ID",
            OAuthProviders.OneDrive.id to "EXAMPLE_BUILTIN_ONEDRIVE_ID",
            OAuthProviders.Dropbox.id to "EXAMPLE_BUILTIN_DROPBOX_ID",
        ),
    )

    private fun createViewModel(cfg: OAuthConfig): RemotesViewModel = RemotesViewModel(
        context = context,
        repository = repository,
        oauthConfig = cfg,
        oauthStore = store,
        tokenExchanger = tokenExchanger,
        oauthKeyStore = keyStore,
        apiClient = apiClient,
        dispatchers = testDispatchers,
        pendingRemoteResult = PendingRemoteResult(),
    )

    @Test
    fun `setupKindFor routes drive, onedrive, and dropbox to bundled OAuth when built-in IDs exist`() =
        runTest(mainDispatcher.dispatcher) {
            coEvery { repository.providers() } returns sampleProviders()
            val vm = createViewModel(builtInConfig())
            vm.ensureProvidersLoaded()
            advanceUntilIdle()

            assertThat(vm.setupKindFor("drive")).isEqualTo(SetupKind.OAuth(bundled = true))
            assertThat(vm.setupKindFor("onedrive")).isEqualTo(SetupKind.OAuth(bundled = true))
            assertThat(vm.setupKindFor("dropbox")).isEqualTo(SetupKind.OAuth(bundled = true))
            assertThat(vm.setupKindFor("box")).isEqualTo(SetupKind.OAuth(bundled = false))
            assertThat(vm.setupKindFor("s3")).isEqualTo(SetupKind.Credential)
            assertThat(vm.setupKindFor("crypt")).isEqualTo(SetupKind.Wrapper)
        }

    @Test
    fun `setupKindFor routes all three services to daemon OAuth under F-Droid blank config`() =
        runTest(mainDispatcher.dispatcher) {
            coEvery { repository.providers() } returns sampleProviders()
            val vm = createViewModel(fdroidBlankConfig())
            vm.ensureProvidersLoaded()
            advanceUntilIdle()

            assertThat(vm.setupKindFor("drive")).isEqualTo(SetupKind.OAuth(bundled = false))
            assertThat(vm.setupKindFor("onedrive")).isEqualTo(SetupKind.OAuth(bundled = false))
            assertThat(vm.setupKindFor("dropbox")).isEqualTo(SetupKind.OAuth(bundled = false))
        }

    @Test
    fun `setupKindFor uses bundled OAuth when user saved a custom client ID on blank config`() =
        runTest(mainDispatcher.dispatcher) {
            coEvery { repository.providers() } returns sampleProviders()
            savedClientIds.value = mapOf(OAuthProviders.Dropbox.id to "EXAMPLE_CUSTOM_DROPBOX_ID")
            val vm = createViewModel(fdroidBlankConfig())
            vm.ensureProvidersLoaded()
            advanceUntilIdle()

            assertThat(vm.setupKindFor("dropbox")).isEqualTo(SetupKind.OAuth(bundled = true))
            assertThat(vm.setupKindFor("drive")).isEqualTo(SetupKind.OAuth(bundled = false))
            assertThat(vm.setupKindFor("onedrive")).isEqualTo(SetupKind.OAuth(bundled = false))

            // Clearing the saved key returns Dropbox to the rclone daemon form.
            savedClientIds.value = emptyMap()
            advanceUntilIdle()
            assertThat(vm.setupKindFor("dropbox")).isEqualTo(SetupKind.OAuth(bundled = false))
        }

    @Test
    fun `late-loaded existing remotes do not set addedRemoteName`() =
        runTest(mainDispatcher.dispatcher) {
            val vm = createViewModel(builtInConfig())
            val collector = backgroundScope.launch { vm.uiState.collect {} }
            advanceUntilIdle()

            assertThat(vm.uiState.value.remotes).isEmpty()
            assertThat(vm.uiState.value.addedRemoteName).isNull()

            remotesFlow.value = listOf(Remote("existing-drive", "drive"), Remote("existing-s3", "s3"))
            advanceUntilIdle()

            assertThat(vm.uiState.value.remotes).hasSize(2)
            assertThat(vm.uiState.value.addedRemoteName).isNull()
            collector.cancel()
        }

    @Test
    fun `addRemote sets addedRemoteName and closes addSheetOpen, consumeAddedRemote clears it`() =
        runTest(mainDispatcher.dispatcher) {
            coEvery { repository.addRemote(any(), any(), any(), any()) } returns Result.success(Unit)
            coEvery { repository.testConnectivity(any()) } returns Result.success(Unit)
            val vm = createViewModel(builtInConfig())
            val collector = backgroundScope.launch { vm.uiState.collect {} }
            advanceUntilIdle()

            vm.openAddSheet()
            vm.updateAddDraft { it.copy(name = "new-s3", type = "s3") }
            advanceUntilIdle()
            assertThat(vm.uiState.value.addSheetOpen).isTrue()

            vm.addRemote("new-s3", "s3", mapOf("access_key_id" to "EXAMPLE_AK")) { _, _ -> }
            advanceUntilIdle()

            assertThat(vm.uiState.value.addedRemoteName).isEqualTo("new-s3")
            assertThat(vm.uiState.value.addSheetOpen).isFalse()
            assertThat(vm.uiState.value.addDraft).isEqualTo(AddRemoteDraft())

            vm.consumeAddedRemote()
            advanceUntilIdle()
            assertThat(vm.uiState.value.addedRemoteName).isNull()
            collector.cancel()
        }

    @Test
    fun `system OAuth completion sets addedRemoteName for new account but not for reauth`() =
        runTest(mainDispatcher.dispatcher) {
            every { tokenExchanger.authorizeUrl(any()) } returns "https://accounts.example/auth"
            coEvery { tokenExchanger.exchange(any(), any()) } returns Result.success("""{"access_token":"EXAMPLE_TK"}""")
            coEvery { tokenExchanger.providerConfigExtras(any(), any()) } returns Result.success(emptyMap())
            coEvery { repository.addRemote(any(), any(), any()) } returns Result.success(Unit)
            coEvery { repository.testConnectivity(any()) } returns Result.success(Unit)
            val vm = createViewModel(builtInConfig())
            val collector = backgroundScope.launch { vm.uiState.collect {} }
            advanceUntilIdle()

            vm.openAddSheet()
            vm.startOAuth(OAuthProviders.GoogleDrive, "my-drive")
            advanceUntilIdle()
            val pendingSlot = slot<OAuthTokenExchanger.PendingAuth>()
            verify { tokenExchanger.authorizeUrl(capture(pendingSlot)) }

            store.emit(OAuthResult.Success(state = pendingSlot.captured.state, code = "EXAMPLE_CODE"))
            advanceUntilIdle()

            assertThat(vm.uiState.value.addedRemoteName).isEqualTo("my-drive")
            assertThat(vm.uiState.value.addSheetOpen).isFalse()

            // Re-auth must not fire addedRemoteName.
            vm.consumeAddedRemote()
            remotesFlow.value = listOf(Remote("my-drive", "drive", needsReauth = true))
            advanceUntilIdle()
            vm.reauthRemote("my-drive")
            advanceUntilIdle()
            val captured = mutableListOf<OAuthTokenExchanger.PendingAuth>()
            verify(exactly = 2) { tokenExchanger.authorizeUrl(capture(captured)) }
            store.emit(OAuthResult.Success(state = captured.last().state, code = "EXAMPLE_CODE_2"))
            advanceUntilIdle()

            assertThat(vm.uiState.value.addedRemoteName).isNull()
            collector.cancel()
        }

    @Test
    fun `daemon OAuth completion sets addedRemoteName and cancelOAuth cancels active daemon flow`() =
        runTest(mainDispatcher.dispatcher) {
            val states = MutableStateFlow<DaemonOAuthOrchestrator.State>(DaemonOAuthOrchestrator.State.Starting)
            val orchestrator: DaemonOAuthOrchestrator = mockk(relaxUnitFun = true) {
                every { state } returns states
            }
            coEvery { repository.withDaemonForOAuth<Any?>(any()) } coAnswers {
                firstArg<suspend (RcloneDaemon) -> Any?>()(mockk(relaxed = true))
            }
            coEvery { repository.testConnectivity(any()) } returns Result.success(Unit)
            val vm = createViewModel(fdroidBlankConfig())
            vm.daemonOAuthOrchestratorFactory = { orchestrator }
            val collector = backgroundScope.launch { vm.uiState.collect {} }
            advanceUntilIdle()

            vm.openAddSheet()
            vm.startDaemonOAuth(type = "drive", name = "fdroid-drive")
            runCurrent()
            vm.cancelOAuth()
            verify { orchestrator.cancel() }
            advanceUntilIdle()
            assertThat(vm.uiState.value.oauthInProgress).isFalse()

            // Emitting Complete after cancel must not mark an account added.
            states.value = DaemonOAuthOrchestrator.State.Complete("fdroid-drive")
            advanceUntilIdle()
            assertThat(vm.uiState.value.addedRemoteName).isNull()

            // A fresh run completes normally and closes the sheet.
            vm.startDaemonOAuth(type = "drive", name = "fdroid-drive")
            advanceUntilIdle()
            assertThat(vm.uiState.value.addedRemoteName).isEqualTo("fdroid-drive")
            assertThat(vm.uiState.value.addSheetOpen).isFalse()
            collector.cancel()
        }

    @Test
    fun `beginEditRemote omits sensitive fields from editDraft and dismissEditRemote clears draft`() =
        runTest(mainDispatcher.dispatcher) {
            coEvery { repository.providers() } returns sampleProviders()
            coEvery { repository.getRemoteParams("mys3") } returns Result.success(
                mapOf(
                    "type" to "s3",
                    "access_key_id" to "EXAMPLE_KEY_ID",
                    "secret_access_key" to "EXAMPLE_SENSITIVE_VAL",
                ),
            )
            val vm = createViewModel(builtInConfig())
            val collector = backgroundScope.launch { vm.uiState.collect {} }
            advanceUntilIdle()

            vm.beginEditRemote("mys3")
            advanceUntilIdle()

            val editDraft = vm.uiState.value.editDraft
            assertThat(editDraft.values).containsEntry("access_key_id", "EXAMPLE_KEY_ID")
            assertThat(editDraft.values).doesNotContainKey("secret_access_key")
            assertThat(editDraft.values).doesNotContainKey("type")

            vm.updateEditDraft { it.copy(values = it.values + ("secret_access_key" to "EXAMPLE_NEW_VAL")) }
            advanceUntilIdle()
            assertThat(vm.uiState.value.editDraft.values["secret_access_key"]).isEqualTo("EXAMPLE_NEW_VAL")

            vm.dismissEditRemote()
            advanceUntilIdle()
            assertThat(vm.uiState.value.editDraft.values).isEmpty()
            collector.cancel()
        }

    @Test
    fun `draft transitions reset type-specific and step-specific state cleanly`() {
        val cryptDraft = AddRemoteDraft(
            step = AddStep.WrapperPlaceholder("crypt"),
            name = "vault",
            type = "crypt",
            typedValues = mapOf("k" to "v"),
            showAdvanced = true,
            cryptBaseRemote = "gdrive",
            cryptPass = "EXAMPLE_CRED",
            wrapperSelectedRemote = "gdrive",
            wrapperTypedValues = mapOf("x" to "y"),
            daemon = DaemonOAuthDraft(clientId = "id", clientKey = "EXAMPLE_KEY", token = "EXAMPLE_TK"),
            error = "err",
        )
        val switchedType = cryptDraft.withType("s3")
        assertThat(switchedType.typedValues).isEmpty()
        assertThat(switchedType.showAdvanced).isFalse()
        assertThat(switchedType.cryptBaseRemote).isEmpty()
        assertThat(switchedType.cryptPass).isEmpty()

        val backToPicker = cryptDraft.withStep(AddStep.Picker)
        assertThat(backToPicker.type).isEmpty()
        assertThat(backToPicker.wrapperSelectedRemote).isEmpty()
        assertThat(backToPicker.wrapperTypedValues).isEmpty()
        assertThat(backToPicker.daemon).isEqualTo(DaemonOAuthDraft())
        assertThat(backToPicker.error).isNull()
    }

    @Test
    fun `DraftMutableMap forwards incremental mutations without overwriting concurrent edits`() {
        var latest = mapOf("a" to "1")
        val staleAdapter = DraftMutableMap(latest) { transform -> latest = transform(latest) }
        // Simulate an intervening edit to another key while an async reader holds staleAdapter.
        latest = latest + ("host" to "files.example.org")
        staleAdapter["key_pem"] = "EXAMPLE_PEM"
        staleAdapter.remove("a")

        assertThat(latest).containsExactly("host", "files.example.org", "key_pem", "EXAMPLE_PEM")

        staleAdapter.clear()
        assertThat(latest).isEmpty()
    }

    @Test
    fun `reauthRemote on F-Droid blank config uses daemon OAuth and clears reauthInProgress`() =
        runTest(mainDispatcher.dispatcher) {
            val states = MutableStateFlow<DaemonOAuthOrchestrator.State>(DaemonOAuthOrchestrator.State.Starting)
            val orchestrator: DaemonOAuthOrchestrator = mockk(relaxUnitFun = true) {
                every { state } returns states
            }
            coEvery { repository.withDaemonForOAuth<Any?>(any()) } coAnswers {
                firstArg<suspend (RcloneDaemon) -> Any?>()(mockk(relaxed = true))
            }
            coEvery { repository.testConnectivity(any()) } returns Result.success(Unit)
            remotesFlow.value = listOf(Remote("fdroid-drive", "drive", needsReauth = true))
            val vm = createViewModel(fdroidBlankConfig())
            vm.daemonOAuthOrchestratorFactory = { orchestrator }
            val collector = backgroundScope.launch { vm.uiState.collect {} }
            advanceUntilIdle()

            vm.reauthRemote("fdroid-drive")
            runCurrent()
            assertThat(vm.uiState.value.reauthInProgress).contains("fdroid-drive")

            states.value = DaemonOAuthOrchestrator.State.Complete("fdroid-drive")
            advanceUntilIdle()
            assertThat(vm.uiState.value.reauthInProgress).doesNotContain("fdroid-drive")
            assertThat(vm.uiState.value.addedRemoteName).isNull()
            collector.cancel()
        }

    @Test
    fun `singleton OAuthStore routes redirect only to the ViewModel that started OAuth`() =
        runTest(mainDispatcher.dispatcher) {
            every { tokenExchanger.authorizeUrl(any()) } returns "https://accounts.example/auth"
            coEvery { tokenExchanger.exchange(any(), any()) } returns Result.success("""{"access_token":"EXAMPLE_TK"}""")
            coEvery { tokenExchanger.providerConfigExtras(any(), any()) } returns Result.success(emptyMap())
            coEvery { repository.addRemote(any(), any(), any()) } returns Result.success(Unit)
            coEvery { repository.testConnectivity(any()) } returns Result.success(Unit)

            val remotesTabVm = createViewModel(builtInConfig())
            val addScreenVm = createViewModel(builtInConfig())
            val c1 = backgroundScope.launch { remotesTabVm.uiState.collect {} }
            val c2 = backgroundScope.launch { addScreenVm.uiState.collect {} }
            advanceUntilIdle()

            addScreenVm.startOAuth(OAuthProviders.GoogleDrive, "from-add-screen")
            advanceUntilIdle()
            val pendingSlot = slot<OAuthTokenExchanger.PendingAuth>()
            verify { tokenExchanger.authorizeUrl(capture(pendingSlot)) }

            store.emit(OAuthResult.Success(state = pendingSlot.captured.state, code = "EXAMPLE_CODE"))
            advanceUntilIdle()

            assertThat(addScreenVm.uiState.value.addedRemoteName).isEqualTo("from-add-screen")
            assertThat(remotesTabVm.uiState.value.addedRemoteName).isNull()
            assertThat(remotesTabVm.uiState.value.message).isNull()
            c1.cancel()
            c2.cancel()
        }

    @Test
    fun `customClientIdsLoaded waits for first DataStore emission`() =
        runTest(mainDispatcher.dispatcher) {
            val pendingIds = MutableSharedFlow<Map<String, String>>(replay = 0)
            val pendingKeyStore: OAuthKeyStore = mockk(relaxed = true) {
                every { clientIds } returns pendingIds
            }
            val vm = RemotesViewModel(
                context = context,
                repository = repository,
                oauthConfig = fdroidBlankConfig(),
                oauthStore = store,
                tokenExchanger = tokenExchanger,
                oauthKeyStore = pendingKeyStore,
                apiClient = apiClient,
                dispatchers = testDispatchers,
                pendingRemoteResult = PendingRemoteResult(),
            )
            val collector = backgroundScope.launch { vm.uiState.collect {} }
            advanceUntilIdle()

            assertThat(vm.uiState.value.customClientIdsLoaded).isFalse()

            pendingIds.emit(mapOf(OAuthProviders.Dropbox.id to "EXAMPLE_DBX_ID"))
            advanceUntilIdle()
            assertThat(vm.uiState.value.customClientIdsLoaded).isTrue()
            assertThat(vm.uiState.value.customClientIds).containsEntry(OAuthProviders.Dropbox.id, "EXAMPLE_DBX_ID")
            collector.cancel()
        }

    @Test
    fun `stale completion after cancel and reopen does not close newer add session`() =
        runTest(mainDispatcher.dispatcher) {
            val addGate = CompletableDeferred<Result<Unit>>()
            coEvery { repository.addRemote("first", any(), any(), any()) } coAnswers { addGate.await() }
            coEvery { repository.testConnectivity(any()) } returns Result.success(Unit)
            val vm = createViewModel(builtInConfig())
            val collector = backgroundScope.launch { vm.uiState.collect {} }
            advanceUntilIdle()

            vm.openAddSheet()
            vm.addRemote("first", "s3", emptyMap()) { _, _ -> }
            runCurrent()

            // User closes the first sheet and starts typing in a brand new Add session.
            vm.dismissAddSheet()
            vm.openAddSheet()
            vm.updateAddDraft { it.copy(name = "second-draft") }
            advanceUntilIdle()

            // Delayed completion of the first add must not wipe or close the second session.
            addGate.complete(Result.success(Unit))
            advanceUntilIdle()

            assertThat(vm.uiState.value.addSheetOpen).isTrue()
            assertThat(vm.uiState.value.addDraft.name).isEqualTo("second-draft")
            assertThat(vm.uiState.value.addedRemoteName).isNull()
            collector.cancel()
        }

    @Test
    fun `daemon OAuth cancellation clears unfinished fieldAnswer and token in draft`() =
        runTest(mainDispatcher.dispatcher) {
            val states = MutableStateFlow<DaemonOAuthOrchestrator.State>(DaemonOAuthOrchestrator.State.Starting)
            val orchestrator: DaemonOAuthOrchestrator = mockk(relaxUnitFun = true) {
                every { state } returns states
            }
            coEvery { repository.withDaemonForOAuth<Any?>(any()) } coAnswers {
                firstArg<suspend (RcloneDaemon) -> Any?>()(mockk(relaxed = true))
            }
            val vm = createViewModel(fdroidBlankConfig())
            vm.daemonOAuthOrchestratorFactory = { orchestrator }
            val collector = backgroundScope.launch { vm.uiState.collect {} }
            advanceUntilIdle()

            vm.updateAddDraft {
                it.copy(daemon = DaemonOAuthDraft(clientId = "EXAMPLE_ID", fieldAnswer = "EXAMPLE_ANS", token = "EXAMPLE_TK"))
            }
            vm.startDaemonOAuth(type = "onedrive", name = "od")
            runCurrent()
            states.value = DaemonOAuthOrchestrator.State.Cancelled
            advanceUntilIdle()

            assertThat(vm.uiState.value.addDraft.daemon.fieldAnswer).isEmpty()
            assertThat(vm.uiState.value.addDraft.daemon.token).isEmpty()
            assertThat(vm.uiState.value.addDraft.daemon.clientId).isEqualTo("EXAMPLE_ID")
            collector.cancel()
        }

    @Test
    fun `shouldShowOAuthProgressDialog hides modal while daemon prompt needs user input`() {
        assertThat(shouldShowOAuthProgressDialog(RemotesUiState(oauthInProgress = false))).isFalse()
        assertThat(shouldShowOAuthProgressDialog(RemotesUiState(oauthInProgress = true))).isTrue()
        assertThat(
            shouldShowOAuthProgressDialog(
                RemotesUiState(oauthInProgress = true, daemonOAuthTokenPrompt = "paste token"),
            ),
        ).isFalse()
        assertThat(
            shouldShowOAuthProgressDialog(
                RemotesUiState(
                    oauthInProgress = true,
                    daemonOAuthFieldPrompt = DaemonOAuthFieldPrompt("drive_id", "drive_id", "Pick drive"),
                ),
            ),
        ).isFalse()
    }

    @Test
    fun `stale add and crypt failures after dismiss and reopen do not write into new draft`() =
        runTest(mainDispatcher.dispatcher) {
            val addGate = CompletableDeferred<Result<Unit>>()
            val cryptGate = CompletableDeferred<Result<Unit>>()
            coEvery { repository.addRemote("old-s3", any(), any(), any()) } coAnswers { addGate.await() }
            coEvery { repository.addCryptRemote("old-crypt", any(), any(), any()) } coAnswers { cryptGate.await() }
            val vm = createViewModel(builtInConfig())
            val collector = backgroundScope.launch { vm.uiState.collect {} }
            advanceUntilIdle()

            vm.openAddSheet()
            vm.addRemote("old-s3", "s3", emptyMap()) { _, _ -> }
            vm.createCrypt("old-crypt", "base", "", "EXAMPLE_CRED", "") { _, _ -> }
            runCurrent()

            vm.dismissAddSheet()
            vm.openAddSheet()
            vm.updateAddDraft { it.copy(name = "fresh-draft") }
            advanceUntilIdle()

            addGate.complete(Result.failure(RuntimeException("old add failed")))
            cryptGate.complete(Result.failure(RuntimeException("old crypt failed")))
            advanceUntilIdle()

            assertThat(vm.uiState.value.addDraft.name).isEqualTo("fresh-draft")
            assertThat(vm.uiState.value.addDraft.error).isNull()
            collector.cancel()
        }

    @Test
    fun `BYO Google daemon handoff preserves originating add session across suspended key reads`() =
        runTest(mainDispatcher.dispatcher) {
            val idGate = CompletableDeferred<String?>()
            coEvery { keyStore.clientId(OAuthProviders.GoogleDrive.id) } coAnswers { idGate.await() }
            coEvery { keyStore.clientSecret(OAuthProviders.GoogleDrive.id) } returns "EXAMPLE_KEY"
            val states = MutableStateFlow<DaemonOAuthOrchestrator.State>(
                DaemonOAuthOrchestrator.State.Complete("first-drive"),
            )
            val orchestrator: DaemonOAuthOrchestrator = mockk(relaxUnitFun = true) {
                every { state } returns states
            }
            coEvery { repository.withDaemonForOAuth<Any?>(any()) } coAnswers {
                firstArg<suspend (RcloneDaemon) -> Any?>()(mockk(relaxed = true))
            }
            coEvery { repository.testConnectivity(any()) } returns Result.success(Unit)
            val vm = createViewModel(builtInConfig())
            vm.daemonOAuthOrchestratorFactory = { orchestrator }
            val collector = backgroundScope.launch { vm.uiState.collect {} }
            advanceUntilIdle()

            vm.openAddSheet()
            vm.startOAuth(OAuthProviders.GoogleDrive, "first-drive")
            runCurrent()

            // Dismiss session A and open session B while clientId() is still suspended.
            vm.dismissAddSheet()
            vm.openAddSheet()
            vm.updateAddDraft { it.copy(name = "session-b-draft") }
            runCurrent()

            idGate.complete("EXAMPLE_BYO_GID")
            advanceUntilIdle()

            assertThat(vm.uiState.value.addSheetOpen).isTrue()
            assertThat(vm.uiState.value.addDraft.name).isEqualTo("session-b-draft")
            assertThat(vm.uiState.value.addedRemoteName).isNull()
            collector.cancel()
        }

    @Test
    fun `superseded daemon run finally does not clear a newer run state`() =
        runTest(mainDispatcher.dispatcher) {
            val refreshGate = CompletableDeferred<Result<Unit>>()
            val statesA = MutableStateFlow<DaemonOAuthOrchestrator.State>(
                DaemonOAuthOrchestrator.State.Complete("first"),
            )
            val statesB = MutableStateFlow<DaemonOAuthOrchestrator.State>(
                DaemonOAuthOrchestrator.State.AwaitingFieldInput("drive_id", "drive_id", "Pick drive"),
            )
            val orchA: DaemonOAuthOrchestrator = mockk(relaxUnitFun = true) { every { state } returns statesA }
            val orchB: DaemonOAuthOrchestrator = mockk(relaxUnitFun = true) { every { state } returns statesB }
            var calls = 0
            var refreshCalls = 0
            coEvery { repository.withDaemonForOAuth<Any?>(any()) } coAnswers {
                firstArg<suspend (RcloneDaemon) -> Any?>()(mockk(relaxed = true))
            }
            coEvery { repository.testConnectivity(any()) } returns Result.success(Unit)
            coEvery { repository.refresh() } coAnswers {
                if (refreshCalls++ == 0) {
                    Result.success(Unit)
                } else {
                    withContext(NonCancellable) { refreshGate.await() }
                }
            }
            val vm = createViewModel(fdroidBlankConfig())
            vm.daemonOAuthOrchestratorFactory = { if (calls++ == 0) orchA else orchB }
            val collector = backgroundScope.launch { vm.uiState.collect {} }
            advanceUntilIdle()

            // Run A finishes withDaemonForOAuth and suspends inside repository.refresh().
            vm.startDaemonOAuth(type = "onedrive", name = "first")
            runCurrent()

            // User cancels A (clearing oauthInProgress) and starts run B while A is still in refresh().
            vm.cancelOAuth()
            vm.updateAddDraft { it.copy(daemon = DaemonOAuthDraft(fieldAnswer = "EXAMPLE_B_ANS")) }
            vm.startDaemonOAuth(type = "onedrive", name = "second")
            runCurrent()
            assertThat(vm.uiState.value.daemonOAuthFieldPrompt?.optionName).isEqualTo("drive_id")

            // Now run A finishes refresh() and hits its finally block; run B must stay intact.
            refreshGate.complete(Result.success(Unit))
            runCurrent()

            assertThat(vm.uiState.value.oauthInProgress).isTrue()
            assertThat(vm.uiState.value.daemonOAuthFieldPrompt?.optionName).isEqualTo("drive_id")
            assertThat(vm.uiState.value.addDraft.daemon.fieldAnswer).isEqualTo("EXAMPLE_B_ANS")

            statesB.value = DaemonOAuthOrchestrator.State.Cancelled
            advanceUntilIdle()
            collector.cancel()
        }

    @Test
    fun `reauthRemote awaits saved client IDs before routing and passes isReauth to orchestrator`() =
        runTest(mainDispatcher.dispatcher) {
            val pendingIds = MutableSharedFlow<Map<String, String>>(replay = 0)
            val pendingKeyStore: OAuthKeyStore = mockk(relaxed = true) {
                every { clientIds } returns pendingIds
                coEvery { clientId(OAuthProviders.Dropbox.id) } returns "EXAMPLE_DBX_ID"
            }
            every { tokenExchanger.authorizeUrl(any()) } returns "https://www.dropbox.com/oauth2/authorize"
            remotesFlow.value = listOf(Remote("my-dbx", "dropbox", needsReauth = true))
            val vm = RemotesViewModel(
                context = context,
                repository = repository,
                oauthConfig = fdroidBlankConfig(),
                oauthStore = store,
                tokenExchanger = tokenExchanger,
                oauthKeyStore = pendingKeyStore,
                apiClient = apiClient,
                dispatchers = testDispatchers,
                pendingRemoteResult = PendingRemoteResult(),
            )
            val collector = backgroundScope.launch { vm.uiState.collect {} }
            advanceUntilIdle()

            // Trigger reauth before DataStore delivers its first emission.
            vm.reauthRemote("my-dbx")
            runCurrent()
            coVerify(exactly = 0) { repository.withDaemonForOAuth<Any?>(any()) }

            // Saved client ID arrives -> must route to SystemOAuth (not daemon OAuth).
            pendingIds.emit(mapOf(OAuthProviders.Dropbox.id to "EXAMPLE_DBX_ID"))
            advanceUntilIdle()

            assertThat(vm.launchUrl.value).isEqualTo("https://www.dropbox.com/oauth2/authorize")
            coVerify(exactly = 0) { repository.withDaemonForOAuth<Any?>(any()) }
            collector.cancel()
        }

    @Test
    fun `reauthRemote clears reauthInProgress on startup throw and aborts working config on cancel`() =
        runTest(mainDispatcher.dispatcher) {
            remotesFlow.value = listOf(Remote("fdroid-drive", "drive", needsReauth = true))
            val states = MutableStateFlow<DaemonOAuthOrchestrator.State>(DaemonOAuthOrchestrator.State.Cancelled)
            val startSlot = slot<DaemonOAuthOrchestrator.StartRequest>()
            val orchestrator: DaemonOAuthOrchestrator = mockk(relaxUnitFun = true) {
                every { state } returns states
            }
            var attempt = 0
            var blockThrewOnCancel = false
            coEvery { repository.withDaemonForOAuth<Any?>(any()) } coAnswers {
                attempt++
                if (attempt == 1) {
                    throw RuntimeException("Stop running syncs before modifying remotes.")
                }
                try {
                    firstArg<suspend (RcloneDaemon) -> Any?>()(mockk(relaxed = true))
                } catch (e: Throwable) {
                    blockThrewOnCancel = true
                    throw e
                }
            }
            val vm = createViewModel(fdroidBlankConfig())
            vm.daemonOAuthOrchestratorFactory = { orchestrator }
            val collector = backgroundScope.launch { vm.uiState.collect {} }
            advanceUntilIdle()

            // Attempt 1 throws during daemon startup -> reauthInProgress must clear so retry works.
            vm.reauthRemote("fdroid-drive")
            advanceUntilIdle()
            assertThat(vm.uiState.value.reauthInProgress).doesNotContain("fdroid-drive")

            // Attempt 2 runs daemon reauth with isReauth=true and cancels -> must throw out of
            // withDaemonForOAuth so RcloneEngineImpl discards the working config instead of persisting.
            vm.reauthRemote("fdroid-drive")
            advanceUntilIdle()
            verify { orchestrator.start(capture(startSlot), any(), any()) }
            assertThat(startSlot.captured.isReauth).isTrue()
            assertThat(blockThrewOnCancel).isTrue()
            assertThat(vm.uiState.value.reauthInProgress).doesNotContain("fdroid-drive")
            collector.cancel()
        }

    @Test
    fun `stale submitEdit success and failure do not close or corrupt a newer edit session`() =
        runTest(mainDispatcher.dispatcher) {
            val updateGateA = CompletableDeferred<Result<Unit>>()
            val updateGateB = CompletableDeferred<Result<Unit>>()
            coEvery { repository.providers() } returns sampleProviders()
            coEvery { repository.getRemoteParams("s3-a") } returns Result.success(
                mapOf("type" to "s3", "access_key_id" to "EXAMPLE_A"),
            )
            coEvery { repository.getRemoteParams("s3-b") } returns Result.success(
                mapOf("type" to "s3", "access_key_id" to "EXAMPLE_B"),
            )
            coEvery { repository.updateRemote("s3-a", any(), any()) } coAnswers { updateGateA.await() }
            coEvery { repository.updateRemote("s3-b", any(), any()) } coAnswers { updateGateB.await() }
            val vm = createViewModel(builtInConfig())
            val collector = backgroundScope.launch { vm.uiState.collect {} }
            advanceUntilIdle()

            // Start edit on s3-a and submit a change that suspends.
            vm.beginEditRemote("s3-a")
            advanceUntilIdle()
            vm.submitEdit("s3-a", mapOf("access_key_id" to "EXAMPLE_A_NEW")) { _, _ -> }
            runCurrent()

            // Dismiss s3-a and open s3-b.
            vm.dismissEditRemote()
            vm.beginEditRemote("s3-b")
            advanceUntilIdle()
            vm.updateEditDraft { it.copy(values = it.values + ("access_key_id" to "EXAMPLE_B_TYPED")) }
            runCurrent()

            // Delayed success of s3-a must NOT close s3-b or wipe its draft.
            updateGateA.complete(Result.success(Unit))
            advanceUntilIdle()
            assertThat(vm.uiState.value.editMode?.remoteName).isEqualTo("s3-b")
            assertThat(vm.uiState.value.editDraft.values["access_key_id"]).isEqualTo("EXAMPLE_B_TYPED")

            // Now submit s3-b, dismiss, reopen s3-a, and fail s3-b -> error must NOT land in s3-a.
            vm.submitEdit("s3-b", mapOf("access_key_id" to "EXAMPLE_B_TYPED")) { _, _ -> }
            runCurrent()
            vm.dismissEditRemote()
            vm.beginEditRemote("s3-a")
            advanceUntilIdle()

            updateGateB.complete(Result.failure(RuntimeException("s3-b failed")))
            advanceUntilIdle()
            assertThat(vm.uiState.value.editMode?.remoteName).isEqualTo("s3-a")
            assertThat(vm.uiState.value.editDraft.error).isNull()
            collector.cancel()
        }

    @Test
    fun `cancelOAuth during suspended daemon startup cancels setup job before orchestrator starts`() =
        runTest(mainDispatcher.dispatcher) {
            val startupGate = CompletableDeferred<Unit>()
            var orchestratorCreated = false
            coEvery { repository.withDaemonForOAuth<Any?>(any()) } coAnswers {
                startupGate.await()
                firstArg<suspend (RcloneDaemon) -> Any?>()(mockk(relaxed = true))
            }
            val vm = createViewModel(fdroidBlankConfig())
            vm.daemonOAuthOrchestratorFactory = {
                orchestratorCreated = true
                mockk(relaxUnitFun = true)
            }
            val collector = backgroundScope.launch { vm.uiState.collect {} }
            advanceUntilIdle()

            vm.startDaemonOAuth(type = "drive", name = "my-drive")
            runCurrent()
            vm.cancelOAuth()
            startupGate.complete(Unit)
            advanceUntilIdle()

            assertThat(orchestratorCreated).isFalse()
            assertThat(vm.uiState.value.oauthInProgress).isFalse()
            collector.cancel()
        }

    @Test
    fun `failed daemon add when existing remote loads late relies on rollback without deleting`() =
        runTest(mainDispatcher.dispatcher) {
            val states = MutableStateFlow<DaemonOAuthOrchestrator.State>(DaemonOAuthOrchestrator.State.Starting)
            val orchestrator: DaemonOAuthOrchestrator = mockk(relaxUnitFun = true) {
                every { state } returns states
            }
            var persistedWorkingConfig = false
            coEvery { repository.withDaemonForOAuth<Any?>(any()) } coAnswers {
                val res = firstArg<suspend (RcloneDaemon) -> Any?>()(mockk(relaxed = true))
                persistedWorkingConfig = true
                res
            }
            val vm = createViewModel(fdroidBlankConfig())
            vm.daemonOAuthOrchestratorFactory = { orchestrator }
            val collector = backgroundScope.launch { vm.uiState.collect {} }
            advanceUntilIdle()

            // Start OAuth while remotesFlow is still empty (late load).
            vm.startDaemonOAuth(type = "drive", name = "drive1")
            runCurrent()
            remotesFlow.value = listOf(Remote("drive1", "drive"))
            runCurrent()

            states.value = DaemonOAuthOrchestrator.State.Failed("sign-in failed")
            advanceUntilIdle()

            assertThat(persistedWorkingConfig).isFalse()
            coVerify(exactly = 0) { repository.deleteRemote(any()) }
            collector.cancel()
        }

    @Test
    fun `cancelOAuth during SystemOAuth token exchange invalidates result and preserves draft`() =
        runTest(mainDispatcher.dispatcher) {
            val exchangeGate = CompletableDeferred<Result<String>>()
            every { tokenExchanger.authorizeUrl(any()) } returns "https://accounts.example/auth"
            coEvery { tokenExchanger.exchange(any(), any()) } coAnswers { exchangeGate.await() }
            coEvery { tokenExchanger.providerConfigExtras(any(), any()) } returns Result.success(emptyMap())
            coEvery { repository.addRemote(any(), any(), any()) } returns Result.success(Unit)
            val vm = createViewModel(builtInConfig())
            val collector = backgroundScope.launch { vm.uiState.collect {} }
            advanceUntilIdle()

            vm.openAddSheet()
            vm.startOAuth(OAuthProviders.GoogleDrive, "cancelled-drive")
            advanceUntilIdle()
            val pendingSlot = slot<OAuthTokenExchanger.PendingAuth>()
            verify { tokenExchanger.authorizeUrl(capture(pendingSlot)) }

            // Redirect arrives and suspends inside tokenExchanger.exchange().
            store.emit(OAuthResult.Success(state = pendingSlot.captured.state, code = "EXAMPLE_CODE"))
            runCurrent()

            // User taps Cancel and edits a replacement draft while exchange is still in flight.
            vm.cancelOAuth()
            vm.updateAddDraft { it.copy(name = "replacement-draft") }
            runCurrent()

            // In-flight exchange completes: must not save remote or close/wipe replacement draft.
            exchangeGate.complete(Result.success("""{"access_token":"EXAMPLE_TK"}"""))
            advanceUntilIdle()

            coVerify(exactly = 0) { repository.addRemote(any(), any(), any()) }
            assertThat(vm.uiState.value.addSheetOpen).isTrue()
            assertThat(vm.uiState.value.addDraft.name).isEqualTo("replacement-draft")
            assertThat(vm.uiState.value.addedRemoteName).isNull()
            collector.cancel()
        }

    @Test
    fun `cancelOAuth during SystemOAuth addRemote cancels save and preserves replacement draft`() =
        runTest(mainDispatcher.dispatcher) {
            val addGate = CompletableDeferred<Unit>()
            var saveCancelled = false
            var saveCompleted = false
            every { tokenExchanger.authorizeUrl(any()) } returns "https://accounts.example/auth"
            coEvery { tokenExchanger.exchange(any(), any()) } returns
                Result.success("""{"access_token":"EXAMPLE_TK"}""")
            coEvery { tokenExchanger.providerConfigExtras(any(), any()) } returns Result.success(emptyMap())
            coEvery { repository.addRemote(any(), any(), any()) } coAnswers {
                try {
                    addGate.await()
                    saveCompleted = true
                    Result.success(Unit)
                } catch (e: CancellationException) {
                    saveCancelled = true
                    throw e
                }
            }
            val vm = createViewModel(builtInConfig())
            val collector = backgroundScope.launch { vm.uiState.collect {} }
            advanceUntilIdle()

            vm.openAddSheet()
            vm.startOAuth(OAuthProviders.GoogleDrive, "cancelled-save")
            advanceUntilIdle()
            val pendingSlot = slot<OAuthTokenExchanger.PendingAuth>()
            verify { tokenExchanger.authorizeUrl(capture(pendingSlot)) }

            // Redirect arrives, exchanges token, and suspends inside repository.addRemote().
            store.emit(OAuthResult.Success(state = pendingSlot.captured.state, code = "EXAMPLE_CODE"))
            runCurrent()

            // User taps Cancel while addRemote is suspended and edits a replacement draft.
            vm.cancelOAuth()
            vm.updateAddDraft { it.copy(name = "replacement-draft") }
            advanceUntilIdle()

            assertThat(saveCancelled).isTrue()
            assertThat(saveCompleted).isFalse()
            assertThat(vm.uiState.value.addSheetOpen).isTrue()
            assertThat(vm.uiState.value.addDraft.name).isEqualTo("replacement-draft")
            assertThat(vm.uiState.value.addedRemoteName).isNull()
            collector.cancel()
        }

    @Test
    fun `cancelled daemon run finally does not clear oauthInProgress owned by newer system OAuth`() =
        runTest(mainDispatcher.dispatcher) {
            val refreshGate = CompletableDeferred<Result<Unit>>()
            val states = MutableStateFlow<DaemonOAuthOrchestrator.State>(
                DaemonOAuthOrchestrator.State.Complete("daemon-drive"),
            )
            val orchestrator: DaemonOAuthOrchestrator = mockk(relaxUnitFun = true) {
                every { state } returns states
            }
            var refreshCalls = 0
            coEvery { repository.withDaemonForOAuth<Any?>(any()) } coAnswers {
                firstArg<suspend (RcloneDaemon) -> Any?>()(mockk(relaxed = true))
            }
            coEvery { repository.testConnectivity(any()) } returns Result.success(Unit)
            coEvery { repository.refresh() } coAnswers {
                if (refreshCalls++ == 0) Result.success(Unit) else refreshGate.await()
            }
            every { tokenExchanger.authorizeUrl(any()) } returns "https://accounts.example/auth"
            val vm = createViewModel(builtInConfig())
            vm.daemonOAuthOrchestratorFactory = { orchestrator }
            val collector = backgroundScope.launch { vm.uiState.collect {} }
            advanceUntilIdle()

            // Daemon run commits and suspends inside NonCancellable refresh().
            vm.startDaemonOAuth(type = "box", name = "daemon-box")
            runCurrent()

            // User cancels and starts a SystemOAuthFlow while daemon run is still unwinding.
            vm.cancelOAuth()
            vm.startOAuth(OAuthProviders.GoogleDrive, "sys-drive")
            runCurrent()
            assertThat(vm.uiState.value.oauthInProgress).isTrue()

            // Daemon run finishes refresh() and hits finally -> must NOT clear system oauthInProgress.
            refreshGate.complete(Result.success(Unit))
            runCurrent()
            assertThat(vm.uiState.value.oauthInProgress).isTrue()
            collector.cancel()
        }

    @Test
    fun `cancel during daemon post-commit handleComplete still finishes refresh and clears needsReauth`() =
        runTest(mainDispatcher.dispatcher) {
            val refreshGate = CompletableDeferred<Result<Unit>>()
            val states = MutableStateFlow<DaemonOAuthOrchestrator.State>(
                DaemonOAuthOrchestrator.State.Complete("fdroid-drive"),
            )
            val orchestrator: DaemonOAuthOrchestrator = mockk(relaxUnitFun = true) {
                every { state } returns states
            }
            var refreshCalls = 0
            coEvery { repository.withDaemonForOAuth<Any?>(any()) } coAnswers {
                firstArg<suspend (RcloneDaemon) -> Any?>()(mockk(relaxed = true))
            }
            coEvery { repository.refresh() } coAnswers {
                if (refreshCalls++ == 0) Result.success(Unit) else refreshGate.await()
            }
            coEvery { repository.testConnectivity(any()) } returns Result.success(Unit)
            remotesFlow.value = listOf(Remote("fdroid-drive", "drive", needsReauth = true))
            val vm = createViewModel(fdroidBlankConfig())
            vm.daemonOAuthOrchestratorFactory = { orchestrator }
            val collector = backgroundScope.launch { vm.uiState.collect {} }
            advanceUntilIdle()

            vm.reauthRemote("fdroid-drive")
            runCurrent()

            // Cancel while handleComplete is suspended in refresh() after commit.
            vm.cancelOAuth()
            refreshGate.complete(Result.success(Unit))
            advanceUntilIdle()

            coVerify { repository.setNeedsReauth("fdroid-drive", false) }
            assertThat(vm.uiState.value.reauthInProgress).doesNotContain("fdroid-drive")
            collector.cancel()
        }

    @Test
    fun `unrelated redirect during in-flight system OAuth exchange does not cancel valid sign-in`() =
        runTest(mainDispatcher.dispatcher) {
            val exchangeGate = CompletableDeferred<Result<String>>()
            every { tokenExchanger.authorizeUrl(any()) } returns "https://accounts.example/auth"
            coEvery { tokenExchanger.exchange(any(), any()) } coAnswers { exchangeGate.await() }
            coEvery { tokenExchanger.providerConfigExtras(any(), any()) } returns Result.success(emptyMap())
            coEvery { repository.addRemote(any(), any(), any()) } returns Result.success(Unit)
            coEvery { repository.testConnectivity(any()) } returns Result.success(Unit)
            val vm = createViewModel(builtInConfig())
            val collector = backgroundScope.launch { vm.uiState.collect {} }
            advanceUntilIdle()

            vm.openAddSheet()
            vm.startOAuth(OAuthProviders.GoogleDrive, "valid-drive")
            advanceUntilIdle()
            val pendingSlot = slot<OAuthTokenExchanger.PendingAuth>()
            verify { tokenExchanger.authorizeUrl(capture(pendingSlot)) }

            // Valid redirect consumes pending auth and suspends in token exchange.
            store.emit(OAuthResult.Success(state = pendingSlot.captured.state, code = "EXAMPLE_CODE"))
            runCurrent()

            // Spoofed/unrelated redirects (both Success and Error) arrive mid-exchange.
            store.emit(OAuthResult.Success(state = "EXAMPLE_UNRELATED_STATE", code = "EXAMPLE_BAD"))
            runCurrent()
            store.emit(OAuthResult.Error(state = "EXAMPLE_UNRELATED_STATE", message = "access_denied"))
            runCurrent()

            // Valid exchange completes and adds the account intact.
            exchangeGate.complete(Result.success("""{"access_token":"EXAMPLE_TK"}"""))
            advanceUntilIdle()

            assertThat(vm.uiState.value.addedRemoteName).isEqualTo("valid-drive")
            assertThat(vm.uiState.value.addSheetOpen).isFalse()
            collector.cancel()
        }

    @Test
    fun `cancel after SystemOAuth addRemote commits still clears needsReauth for reauth`() =
        runTest(mainDispatcher.dispatcher) {
            val addGate = CompletableDeferred<Unit>()
            every { tokenExchanger.authorizeUrl(any()) } returns "https://accounts.example/auth"
            coEvery { tokenExchanger.exchange(any(), any()) } returns
                Result.success("""{"access_token":"EXAMPLE_TK"}""")
            coEvery { tokenExchanger.providerConfigExtras(any(), any()) } returns Result.success(emptyMap())
            coEvery { repository.updateRemote("reauth-drive", any(), any()) } coAnswers {
                // Simulate createRemote committing and NonCancellable refresh completing despite cancel.
                withContext(NonCancellable) {
                    addGate.await()
                    Result.success(Unit)
                }
            }
            remotesFlow.value = listOf(Remote("reauth-drive", "drive", needsReauth = true))
            val vm = createViewModel(builtInConfig())
            val collector = backgroundScope.launch { vm.uiState.collect {} }
            advanceUntilIdle()

            vm.reauthRemote("reauth-drive")
            advanceUntilIdle()
            val pendingSlot = slot<OAuthTokenExchanger.PendingAuth>()
            verify { tokenExchanger.authorizeUrl(capture(pendingSlot)) }

            store.emit(OAuthResult.Success(state = pendingSlot.captured.state, code = "EXAMPLE_CODE"))
            runCurrent()

            // Cancel arrives during post-commit refresh; committed reauth still clears needsReauth.
            vm.cancelOAuth()
            addGate.complete(Unit)
            advanceUntilIdle()

            coVerify { repository.setNeedsReauth("reauth-drive", false) }
            assertThat(vm.uiState.value.reauthInProgress).doesNotContain("reauth-drive")
            collector.cancel()
        }

    @Test
    fun `signing in again updates the account in place and blanks a leftover client secret`() =
        runTest(mainDispatcher.dispatcher) {
            every { tokenExchanger.authorizeUrl(any()) } returns "https://accounts.example/auth"
            coEvery { tokenExchanger.exchange(any(), any()) } returns
                Result.success("""{"access_token":"EXAMPLE_TK"}""")
            coEvery { tokenExchanger.providerConfigExtras(any(), any()) } returns Result.success(emptyMap())
            coEvery { repository.updateRemote("Google", any(), any()) } returns Result.success(Unit)
            remotesFlow.value = listOf(Remote("Google", "drive", needsReauth = false))
            val vm = createViewModel(builtInConfig())
            val collector = backgroundScope.launch { vm.uiState.collect {} }
            advanceUntilIdle()

            vm.reauthRemote("Google")
            advanceUntilIdle()
            val pendingSlot = slot<OAuthTokenExchanger.PendingAuth>()
            verify { tokenExchanger.authorizeUrl(capture(pendingSlot)) }
            store.emit(OAuthResult.Success(state = pendingSlot.captured.state, code = "EXAMPLE_CODE"))
            advanceUntilIdle()

            val params = slot<Map<String, String>>()
            coVerify { repository.updateRemote("Google", capture(params), any()) }
            assertThat(params.captured["client_secret"]).isEqualTo("")
            assertThat(params.captured["token"]).contains("EXAMPLE_TK")
            // config/create would replace the whole section and drop the account's other settings.
            coVerify(exactly = 0) { repository.addRemote(any(), any(), any(), any()) }
            coVerify(exactly = 0) { repository.deleteRemote(any()) }
            coVerify { repository.setNeedsReauth("Google", false) }
            collector.cancel()
        }
}
