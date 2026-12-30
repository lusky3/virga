package app.lusk.virga.core.data

import androidx.room.withTransaction
import app.lusk.virga.core.common.error.VirgaError
import app.lusk.virga.core.common.model.Remote
import app.lusk.virga.core.database.VirgaDatabase
import app.lusk.virga.core.database.dao.ConflictDao
import app.lusk.virga.core.database.dao.RemoteDao
import app.lusk.virga.core.database.dao.SyncTaskDao
import app.lusk.virga.core.database.entity.RemoteEntity
import app.lusk.virga.core.rclone.RcloneEngine
import app.lusk.virga.core.rclone.config.RcloneConfigManager
import com.google.common.truth.Truth.assertThat
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.slot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class RemoteRepositoryTest {

    private val db = mockk<VirgaDatabase>()
    private val remoteDao = mockk<RemoteDao>(relaxed = true)
    private val syncTaskDao = mockk<SyncTaskDao>(relaxed = true)
    private val conflictDao = mockk<ConflictDao>(relaxed = true)
    private val engine = mockk<RcloneEngine>()
    private val configManager = mockk<RcloneConfigManager>()

    private lateinit var repo: RemoteRepository

    @BeforeEach fun setUp() {
        // `withTransaction` is a top-level extension on RoomDatabase; stub it to simply
        // run its block so the two DAO deletes are genuinely exercised and verifiable.
        mockkStatic("androidx.room.RoomDatabaseKt")
        val block = slot<suspend () -> Any?>()
        coEvery { db.withTransaction(capture(block)) } coAnswers { block.captured.invoke() }
        repo = RemoteRepository(db, remoteDao, syncTaskDao, conflictDao, engine, configManager)
    }

    // --- refresh ---

    @Test fun `refresh replaces all remotes atomically`() = runTest {
        coEvery { engine.listRemotes() } returns listOf(
            Remote("gdrive", "drive"),
            Remote("mys3", "s3"),
        )

        val result = repo.refresh()

        assertThat(result.isSuccess).isTrue()
        coVerify { remoteDao.replaceAll(match { it.size == 2 && it.any { r -> r.name == "gdrive" } }) }
    }

    @Test fun `refresh propagates engine failure as Result failure`() = runTest {
        coEvery { engine.listRemotes() } throws VirgaError.Network("no connection")

        val result = repo.refresh()

        assertThat(result.isFailure).isTrue()
        assertThat(result.exceptionOrNull()).isInstanceOf(VirgaError.Network::class.java)
    }

    @Test fun `refresh does NOT clear the cache when the live dump is empty`() = runTest {
        // An empty config/dump (e.g. a config that failed to load) must never wipe
        // the user's configured remotes — replaceAll(emptyList) would delete them.
        coEvery { engine.listRemotes() } returns emptyList()

        val result = repo.refresh()

        assertThat(result.isSuccess).isTrue()
        coVerify(exactly = 0) { remoteDao.replaceAll(any()) }
    }

    // --- addRemote ---

    @Test fun `addRemote calls engine_createRemote and then refresh on success`() = runTest {
        coEvery { engine.createRemote("new", "drive", any(), any()) } returns Unit
        coEvery { engine.listRemotes() } returns listOf(Remote("new", "drive"))

        val result = repo.addRemote("new", "drive", mapOf("client_id" to "abc"))

        assertThat(result.isSuccess).isTrue()
        coVerify { engine.createRemote("new", "drive", mapOf("client_id" to "abc"), emptySet()) }
        coVerify { remoteDao.replaceAll(match { it.size == 1 && it[0].name == "new" }) }
    }

    @Test fun `addRemote returns failure and skips refresh when engine fails`() = runTest {
        coEvery { engine.createRemote(any(), any(), any(), any()) } throws
            VirgaError.Rclone(message = "duplicate")

        val result = repo.addRemote("dup", "drive", emptyMap())

        assertThat(result.isFailure).isTrue()
        coVerify(exactly = 0) { remoteDao.replaceAll(any()) }
    }

    @Test fun `addRemote forwards sensitiveKeys to the engine`() = runTest {
        coEvery { engine.createRemote(any(), any(), any(), any()) } returns Unit
        coEvery { engine.listRemotes() } returns listOf(Remote("sftp1", "sftp"))

        val result = repo.addRemote("sftp1", "sftp", mapOf("pass" to "p"), sensitiveKeys = setOf("pass"))

        assertThat(result.isSuccess).isTrue()
        coVerify { engine.createRemote("sftp1", "sftp", mapOf("pass" to "p"), setOf("pass")) }
    }

    // --- deleteRemote ---

    @Test fun `deleteRemote calls engine then removes from dao`() = runTest {
        coEvery { engine.deleteRemote("old") } returns Unit

        val result = repo.deleteRemote("old")

        assertThat(result.isSuccess).isTrue()
        coVerify { engine.deleteRemote("old") }
        coVerify { remoteDao.deleteByName("old") }
        // Tasks pointing at the deleted remote are cleaned up too.
        coVerify { syncTaskDao.deleteByRemoteName("old") }
    }

    @Test fun `deleteRemote returns failure and skips dao when engine fails`() = runTest {
        coEvery { engine.deleteRemote(any()) } throws
            VirgaError.Rclone(message = "not found")

        val result = repo.deleteRemote("ghost")

        assertThat(result.isFailure).isTrue()
        coVerify(exactly = 0) { remoteDao.deleteByName(any()) }
    }

    // --- importConfig ---

    @Test fun `importConfig returns failure for blank content without calling engine`() = runTest {
        val result = repo.importConfig("   ")

        assertThat(result.isFailure).isTrue()
        assertThat(result.exceptionOrNull()).isInstanceOf(VirgaError.Rclone::class.java)
        coVerify(exactly = 0) { engine.importConfig(any()) }
    }

    @Test fun `importConfig calls engine and then refresh on success`() = runTest {
        coEvery { engine.importConfig(any()) } returns Unit
        coEvery { engine.listRemotes() } returns listOf(Remote("imported", "drive"))

        val result = repo.importConfig("[imported]\ntype=drive\n")

        assertThat(result.isSuccess).isTrue()
        coVerify { engine.importConfig("[imported]\ntype=drive\n") }
    }

    // --- addCryptRemote ---

    @Test fun `addCryptRemote delegates to engine_createCryptRemote and then refreshes`() = runTest {
        coEvery { engine.createCryptRemote("enc", "gdrive:vault", "s3cr3t", null) } returns Unit
        coEvery { engine.listRemotes() } returns listOf(Remote("enc", "crypt"))

        val result = repo.addCryptRemote("enc", "gdrive:vault", "s3cr3t", null)

        assertThat(result.isSuccess).isTrue()
        coVerify { engine.createCryptRemote("enc", "gdrive:vault", "s3cr3t", null) }
        coVerify { remoteDao.replaceAll(match { it.any { r -> r.name == "enc" } }) }
    }

    @Test fun `addCryptRemote returns failure and skips refresh when engine fails`() = runTest {
        coEvery { engine.createCryptRemote(any(), any(), any(), any()) } throws
            VirgaError.Rclone(message = "base remote not found")

        val result = repo.addCryptRemote("enc", "ghost:", "pass", null)

        assertThat(result.isFailure).isTrue()
        coVerify(exactly = 0) { remoteDao.replaceAll(any()) }
    }

    @Test fun `addCryptRemote forwards salt to engine when provided`() = runTest {
        coEvery { engine.createCryptRemote("enc", "s3:bucket", "pass", "mysalt") } returns Unit
        coEvery { engine.listRemotes() } returns listOf(Remote("enc", "crypt"))

        val result = repo.addCryptRemote("enc", "s3:bucket", "pass", "mysalt")

        assertThat(result.isSuccess).isTrue()
        coVerify { engine.createCryptRemote("enc", "s3:bucket", "pass", "mysalt") }
    }

    @Test fun `testConnectivity flags the account when the sign-in is missing`() = runTest {
        coEvery { engine.testConnectivity("Google") } returns Result.failure(
            VirgaError.Rclone(message = "empty token found - please run \"rclone config reconnect Google:\""),
        )

        val result = repo.testConnectivity("Google")

        assertThat(result.isFailure).isTrue()
        coVerify { remoteDao.setNeedsReauth("Google", true) }
    }

    @Test fun `testConnectivity flags the account on an Auth error`() = runTest {
        coEvery { engine.testConnectivity("Google") } returns Result.failure(VirgaError.Auth("Google", "expired"))

        repo.testConnectivity("Google")

        coVerify { remoteDao.setNeedsReauth("Google", true) }
    }

    @Test fun `testConnectivity never sets or clears the flag for network failures or permission errors`() = runTest {
        coEvery { engine.testConnectivity("a") } returns Result.failure(VirgaError.Network("i/o timeout"))
        coEvery { engine.testConnectivity("b") } returns Result.failure(VirgaError.Rclone(message = "permission denied"))
        coEvery { engine.testConnectivity("c") } returns Result.failure(java.util.concurrent.CancellationException("x"))
        coEvery { engine.testConnectivity("d") } returns Result.success(Unit)

        listOf("a", "b", "c", "d").forEach { repo.testConnectivity(it) }

        coVerify(exactly = 0) { remoteDao.setNeedsReauth(any(), any()) }
    }

    @Test fun `signing in again updates the account in place and keeps its tasks`() = runTest {
        coEvery { engine.updateRemote("Google", any(), any()) } returns Unit
        coEvery { engine.listRemotes() } returns listOf(Remote("Google", "drive"))

        val result = repo.updateRemote("Google", mapOf("token" to "EXAMPLE_TOKEN", "client_secret" to ""))

        assertThat(result.isSuccess).isTrue()
        coVerify(exactly = 0) { engine.deleteRemote(any()) }
        coVerify(exactly = 0) { syncTaskDao.deleteByRemoteName(any()) }
        coVerify(exactly = 0) { remoteDao.deleteByName(any()) }
    }

    // --- exportConfig ---

    @Test fun `testConnectivity delegates to engine`() = runTest {
        coEvery { engine.testConnectivity("gdrive") } returns Result.success(Unit)

        val result = repo.testConnectivity("gdrive")

        assertThat(result.isSuccess).isTrue()
        coVerify { engine.testConnectivity("gdrive") }
    }

    @Test fun `testConnectivity propagates engine failure`() = runTest {
        coEvery { engine.testConnectivity("broken") } returns Result.failure(VirgaError.Network("timeout"))

        val result = repo.testConnectivity("broken")

        assertThat(result.isFailure).isTrue()
        assertThat(result.exceptionOrNull()).isInstanceOf(VirgaError.Network::class.java)
    }

    // --- exportConfig ---

    @Test fun `exportConfig delegates to configManager`() = runTest {
        coEvery { configManager.exportPlaintext() } returns "[gdrive]\ntype=drive\n"

        val content = repo.exportConfig()

        assertThat(content).isEqualTo("[gdrive]\ntype=drive\n")
    }

    @Test fun `exportConfig returns empty string when no config exists`() = runTest {
        coEvery { configManager.exportPlaintext() } returns ""

        assertThat(repo.exportConfig()).isEmpty()
    }

    // --- updateRemote ---

    @Test fun `updateRemote delegates to engine and refreshes on success`() = runTest {
        coEvery { engine.updateRemote("gdrive", mapOf("client_id" to "new"), emptySet()) } returns Unit
        coEvery { engine.listRemotes() } returns listOf(Remote("gdrive", "drive"))

        val result = repo.updateRemote("gdrive", mapOf("client_id" to "new"))

        assertThat(result.isSuccess).isTrue()
        coVerify { engine.updateRemote("gdrive", mapOf("client_id" to "new"), emptySet()) }
    }

    @Test fun `updateRemote returns failure when engine fails`() = runTest {
        coEvery { engine.updateRemote(any(), any(), any()) } throws
            VirgaError.Rclone(message = "not found")

        val result = repo.updateRemote("ghost", mapOf("x" to "y"))

        assertThat(result.isFailure).isTrue()
    }

    @Test fun `updateRemote forwards sensitiveKeys to engine`() = runTest {
        coEvery { engine.updateRemote("sftp1", mapOf("pass" to "p"), setOf("pass")) } returns Unit
        coEvery { engine.listRemotes() } returns listOf(Remote("sftp1", "sftp"))

        val result = repo.updateRemote("sftp1", mapOf("pass" to "p"), setOf("pass"))

        assertThat(result.isSuccess).isTrue()
        coVerify { engine.updateRemote("sftp1", mapOf("pass" to "p"), setOf("pass")) }
    }

    // --- getRemoteParams ---

    @Test fun `getRemoteParams delegates to engine and returns success`() = runTest {
        coEvery { engine.getRemoteParams("gdrive") } returns mapOf("type" to "drive", "client_id" to "abc")

        val result = repo.getRemoteParams("gdrive")

        assertThat(result.isSuccess).isTrue()
        assertThat(result.getOrNull()).containsEntry("type", "drive")
        coVerify { engine.getRemoteParams("gdrive") }
    }

    @Test fun `getRemoteParams returns failure when engine throws`() = runTest {
        coEvery { engine.getRemoteParams(any()) } throws VirgaError.Rclone(message = "not found")

        val result = repo.getRemoteParams("ghost")

        assertThat(result.isFailure).isTrue()
    }

    // --- setNeedsReauth ---

    @Test fun `setNeedsReauth delegates to remoteDao`() = runTest {
        repo.setNeedsReauth("gdrive", true)

        coVerify { remoteDao.setNeedsReauth("gdrive", true) }
    }

    @Test fun `setNeedsReauth can clear the flag`() = runTest {
        repo.setNeedsReauth("gdrive", false)

        coVerify { remoteDao.setNeedsReauth("gdrive", false) }
    }

    // --- renameRemote ---

    @Test fun `renameRemote calls engine then repoints tasks, conflicts, and refreshes`() = runTest {
        coEvery { engine.renameRemote("old", "new") } returns Unit
        coEvery { engine.listRemotes() } returns listOf(Remote("new", "drive"))

        val result = repo.renameRemote("old", "new")

        assertThat(result.isSuccess).isTrue()
        coVerify { engine.renameRemote("old", "new") }
        coVerify { syncTaskDao.repointRemoteName("old", "new") }
        coVerify { conflictDao.repointRemoteName("old", "new") }
        coVerify { remoteDao.replaceAll(match { it.any { r -> r.name == "new" } }) }
    }

    @Test fun `renameRemote does not repoint tasks or conflicts when engine fails`() = runTest {
        coEvery { engine.renameRemote(any(), any()) } throws
            VirgaError.Rclone(message = "not found")

        val result = repo.renameRemote("ghost", "x")

        assertThat(result.isFailure).isTrue()
        coVerify(exactly = 0) { syncTaskDao.repointRemoteName(any(), any()) }
        coVerify(exactly = 0) { conflictDao.repointRemoteName(any(), any()) }
    }

    @Test fun `renameRemote returns failure when repoint fails`() = runTest {
        coEvery { engine.renameRemote("a", "b") } returns Unit
        coEvery { syncTaskDao.repointRemoteName(any(), any()) } throws RuntimeException("db error")

        val result = repo.renameRemote("a", "b")

        assertThat(result.isFailure).isTrue()
    }

    @Test fun `renameRemote repoints conflict rows from old to new remoteName`() = runTest {
        coEvery { engine.renameRemote("gdrive", "gdrive2") } returns Unit
        coEvery { engine.listRemotes() } returns listOf(Remote("gdrive2", "drive"))

        repo.renameRemote("gdrive", "gdrive2")

        coVerify { conflictDao.repointRemoteName("gdrive", "gdrive2") }
    }

    // --- importConfigMerged ---

    @Test fun `importConfigMerged_blankInput_returnsFailure`() = runTest {
        val result = repo.importConfigMerged("   ")

        assertThat(result.isFailure).isTrue()
        assertThat(result.exceptionOrNull()).isInstanceOf(VirgaError.Rclone::class.java)
        coVerify(exactly = 0) { engine.importConfig(any()) }
    }

    @Test fun `importConfigMerged_mergesIntoExistingConfig`() = runTest {
        val existing = "[existing]\ntype = drive\n"
        val incoming = "[new]\ntype = s3\n"
        coEvery { configManager.exportPlaintext() } returns existing
        coEvery { engine.importConfig(any()) } returns Unit
        coEvery { engine.listRemotes() } returns listOf(Remote("existing", "drive"), Remote("new", "s3"))

        val result = repo.importConfigMerged(incoming)

        assertThat(result.isSuccess).isTrue()
        coVerify {
            engine.importConfig(match { text ->
                text.contains("[existing]") && text.contains("[new]")
            })
        }
    }

    @Test fun `importConfigMerged_callsRefreshOnSuccess`() = runTest {
        coEvery { configManager.exportPlaintext() } returns "[a]\ntype = drive\n"
        coEvery { engine.importConfig(any()) } returns Unit
        coEvery { engine.listRemotes() } returns listOf(Remote("a", "drive"), Remote("b", "s3"))

        repo.importConfigMerged("[b]\ntype = s3\n")

        coVerify { remoteDao.replaceAll(any()) }
    }

    // --- exportConfigSection ---

    @Test fun `exportConfigSection_returnsSingleSection`() = runTest {
        coEvery { configManager.exportPlaintext() } returns "[alpha]\ntype = drive\n\n[beta]\ntype = s3\n"

        val result = repo.exportConfigSection("beta")

        assertThat(result).contains("[beta]")
        assertThat(result).doesNotContain("[alpha]")
    }

    // --- exportConfigRedacted ---

    @Test fun `exportConfigRedacted_masksSecrets`() = runTest {
        coEvery { configManager.exportPlaintext() } returns "[r]\ntype = drive\ntoken = mysecret\nclient_id = pub\n"

        val result = repo.exportConfigRedacted()

        assertThat(result).contains("***REDACTED***")
        assertThat(result).doesNotContain("mysecret")
        assertThat(result).contains("client_id = pub")
    }

    // --- exportConfigSectionRedacted ---

    @Test fun `exportConfigSectionRedacted_masksSingleSection`() = runTest {
        val full = "[safe]\ntype = drive\nclient_id = pub\n\n[secret]\ntype = s3\npass = topsecret\n"
        coEvery { configManager.exportPlaintext() } returns full

        val result = repo.exportConfigSectionRedacted("secret")

        assertThat(result).contains("[secret]")
        assertThat(result).doesNotContain("[safe]")
        assertThat(result).contains("***REDACTED***")
        assertThat(result).doesNotContain("topsecret")
    }

    @Test fun `addRemote finishes refresh after createRemote commits even if caller cancels`() = runTest {
        val refreshGate = CompletableDeferred<List<Remote>>()
        coEvery { engine.createRemote("gdrive", "drive", any(), any()) } returns Unit
        coEvery { engine.listRemotes() } coAnswers { refreshGate.await() }

        var outcome: Result<Unit>? = null
        val job = launch {
            outcome = repo.addRemote("gdrive", "drive", mapOf("token" to "EXAMPLE_TK"))
        }
        runCurrent()

        // Cancel after createRemote already committed while refresh is still suspended.
        job.cancel()
        refreshGate.complete(listOf(Remote("gdrive", "drive")))
        job.join()

        assertThat(outcome?.isSuccess).isTrue()
        coVerify { remoteDao.replaceAll(match { it.any { r -> r.name == "gdrive" } }) }
    }
}
