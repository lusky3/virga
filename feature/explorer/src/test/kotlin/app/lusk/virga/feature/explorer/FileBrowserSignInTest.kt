package app.lusk.virga.feature.explorer

import app.lusk.virga.core.common.dispatchers.DispatcherProvider
import app.lusk.virga.core.common.error.VirgaError
import app.lusk.virga.core.common.model.Remote
import app.lusk.virga.core.data.FileBrowserRepository
import app.lusk.virga.core.data.RemoteFolderPickStore
import app.lusk.virga.core.data.RemoteRepository
import app.lusk.virga.core.rclone.RcloneEngine
import com.google.common.truth.Truth.assertThat
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension

/** A listing that fails for a sign-in reason flags the account; other failures do not. */
@OptIn(ExperimentalCoroutinesApi::class)
class FileBrowserSignInTest {

    @JvmField
    @RegisterExtension
    val mainDispatcher = MainDispatcherExtension()

    private val engine: RcloneEngine = mockk(relaxed = true)
    private val repository: RemoteRepository = mockk(relaxed = true) {
        every { remotes } returns MutableStateFlow(listOf(Remote("Google", "drive"), Remote("Web", "webdav")))
    }

    private val testDispatchers = object : DispatcherProvider {
        override val main = mainDispatcher.dispatcher
        override val default = mainDispatcher.dispatcher
        override val io = mainDispatcher.dispatcher
    }

    private fun viewModel() =
        FileBrowserViewModel(FileBrowserRepository(engine), repository, testDispatchers, RemoteFolderPickStore())

    @Test
    fun `empty token error flags the account and asks to sign in`() = runTest(mainDispatcher.dispatcher) {
        val raw = "drive: failed when making oauth client: failed to create oauth client: " +
            "empty token found - please run \"rclone config reconnect Google:\""
        coEvery { engine.listDir(any(), any()) } throws VirgaError.Rclone(message = raw)
        val vm = viewModel()

        vm.selectRemote("Google")
        advanceUntilIdle()

        assertThat(vm.state.value.signInNeeded).isTrue()
        coVerify { repository.setNeedsReauth("Google", true) }
    }

    @Test
    fun `unsupported account type keeps retry but is still flagged`() = runTest(mainDispatcher.dispatcher) {
        coEvery { engine.listDir(any(), any()) } throws VirgaError.Rclone(message = "401 Unauthorized")
        val vm = viewModel()

        vm.selectRemote("Web")
        advanceUntilIdle()

        assertThat(vm.state.value.signInNeeded).isFalse()
        assertThat(vm.state.value.error).isNotNull()
        coVerify { repository.setNeedsReauth("Web", true) }
    }

    @Test
    fun `token refresh timeout does not flag the account`() = runTest(mainDispatcher.dispatcher) {
        coEvery { engine.listDir(any(), any()) } throws
            VirgaError.Rclone(message = "oauth2: cannot fetch token: Post oauth2.googleapis.com/token: i/o timeout")
        val vm = viewModel()

        vm.selectRemote("Google")
        advanceUntilIdle()

        assertThat(vm.state.value.signInNeeded).isFalse()
        coVerify(exactly = 0) { repository.setNeedsReauth(any(), any()) }
    }

    @Test
    fun `network error keeps retry and does not flag the account`() = runTest(mainDispatcher.dispatcher) {
        coEvery { engine.listDir(any(), any()) } throws VirgaError.Network("connection refused")
        val vm = viewModel()

        vm.selectRemote("Google")
        advanceUntilIdle()

        assertThat(vm.state.value.signInNeeded).isFalse()
        assertThat(vm.state.value.error).isNotNull()
        coVerify(exactly = 0) { repository.setNeedsReauth(any(), any()) }
    }

    @Test
    fun `directory not found does not flag the account`() = runTest(mainDispatcher.dispatcher) {
        coEvery { engine.listDir(any(), any()) } throws VirgaError.Rclone(message = "directory not found")
        val vm = viewModel()

        vm.selectRemote("Google")
        advanceUntilIdle()

        assertThat(vm.state.value.signInNeeded).isFalse()
        coVerify(exactly = 0) { repository.setNeedsReauth(any(), any()) }
    }

    @Test
    fun `permission denied on a folder does not flag the account`() = runTest(mainDispatcher.dispatcher) {
        coEvery { engine.listDir(any(), any()) } throws VirgaError.Rclone(message = "permission denied")
        val vm = viewModel()

        vm.selectRemote("Google")
        advanceUntilIdle()

        assertThat(vm.state.value.signInNeeded).isFalse()
        coVerify(exactly = 0) { repository.setNeedsReauth(any(), any()) }
    }

    @Test
    fun `retry after signing in loads the folder and drops the sign-in state`() = runTest(mainDispatcher.dispatcher) {
        coEvery { engine.listDir(any(), any()) } throws VirgaError.Rclone(message = "empty token found")
        val vm = viewModel()
        vm.selectRemote("Google")
        advanceUntilIdle()

        coEvery { engine.listDir(any(), any()) } returns emptyList()
        vm.retry()
        advanceUntilIdle()

        assertThat(vm.state.value.signInNeeded).isFalse()
        assertThat(vm.state.value.error).isNull()
    }
}
