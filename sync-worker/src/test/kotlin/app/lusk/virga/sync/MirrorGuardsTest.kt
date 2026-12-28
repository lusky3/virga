package app.lusk.virga.sync

import app.lusk.virga.core.common.model.SyncDirection
import app.lusk.virga.core.common.model.SyncTask
import app.lusk.virga.core.common.error.VirgaError
import app.lusk.virga.core.rclone.RcloneEngine
import app.lusk.virga.core.rclone.SourceFilter
import com.google.common.truth.Truth.assertThat
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class MirrorGuardsTest {

    private val engine: RcloneEngine = mockk()

    private fun task(direction: SyncDirection, maxDelete: Int? = null, extra: String = "") = SyncTask(
        id = 1, name = "t", sourcePath = "/x", remoteName = "gdrive", remotePath = "/Backup",
        direction = direction, intervalMinutes = null, maxDelete = maxDelete, extraConfig = extra,
    )

    private fun hasFiles(result: Boolean, filter: SourceFilter = SourceFilter()) {
        coEvery { engine.hasFiles(any(), any(), filter) } returns result
    }

    @Test
    fun `upload mirror from an empty folder is stopped`(@TempDir dir: File) = runBlocking {
        hasFiles(false)
        val msg = mirrorSourceProblem(engine, task(SyncDirection.UPLOAD), dir.path)
        assertThat(msg).contains("no files to sync")
        assertThat(msg).contains("before deleting anything")
    }

    @Test
    fun `upload mirror from a missing folder is stopped as unreadable without asking rclone`(@TempDir dir: File) = runBlocking {
        val msg = mirrorSourceProblem(engine, task(SyncDirection.UPLOAD), File(dir, "gone").path)
        assertThat(msg).contains("Can't read")
        coVerify(exactly = 0) { engine.hasFiles(any(), any(), any()) }
    }

    @Test
    fun `upload mirror asks rclone about the folder it will read`(@TempDir dir: File) = runBlocking {
        hasFiles(true)
        assertThat(mirrorSourceProblem(engine, task(SyncDirection.UPLOAD), dir.path)).isNull()
        coVerify { engine.hasFiles(dir.path, "", SourceFilter()) }
    }

    @Test
    fun `download mirror from a cloud folder with no files is stopped`() = runBlocking {
        hasFiles(false)
        val msg = mirrorSourceProblem(engine, task(SyncDirection.DOWNLOAD), "/x")
        assertThat(msg).contains("cloud folder has no files")
        coVerify { engine.hasFiles("gdrive:Backup", "", SourceFilter()) }
    }

    @Test
    fun `download mirror from a cloud folder with files may go on`() = runBlocking {
        hasFiles(true)
        assertThat(mirrorSourceProblem(engine, task(SyncDirection.DOWNLOAD), "/x")).isNull()
    }

    @Test
    fun `the check uses the same filters the sync uses`(@TempDir dir: File) = runBlocking {
        val filtered = task(SyncDirection.UPLOAD).copy(
            filters = "- *.tmp\n\n+ *.jpg\n", minSize = "10k", maxSize = "", minAge = "1d", maxAge = "7d",
        )
        val expected = SourceFilter(listOf("- *.tmp", "+ *.jpg"), minSize = "10k", maxSize = null, minAge = "1d", maxAge = "7d")
        assertThat(filtered.sourceFilter()).isEqualTo(expected)
        // A source whose every file is excluded lists as empty and stops the mirror.
        coEvery { engine.hasFiles(dir.path, "", expected) } returns false
        assertThat(mirrorSourceProblem(engine, filtered, dir.path)).contains("excluded")
        // ...and a download is checked the same way.
        coEvery { engine.hasFiles("gdrive:Backup", "", expected) } returns false
        assertThat(mirrorSourceProblem(engine, filtered.copy(direction = SyncDirection.DOWNLOAD), "/x")).contains("excluded")
    }

    @Test
    fun `a check that can't be completed stops the mirror`(@TempDir dir: File) = runBlocking {
        coEvery { engine.hasFiles(any(), any(), any()) } throws java.io.IOException("offline")
        assertThat(mirrorSourceProblem(engine, task(SyncDirection.UPLOAD), dir.path)).contains("Couldn't check")
        assertThat(mirrorSourceProblem(engine, task(SyncDirection.DOWNLOAD), "/x")).contains("Couldn't check")
    }

    @Test
    fun `network and sign-in errors from the check keep their type`() = runBlocking {
        coEvery { engine.hasFiles(any(), any(), any()) } throws VirgaError.Network("down")
        val net = runCatching { mirrorSourceProblem(engine, task(SyncDirection.DOWNLOAD), "/x") }
        assertThat(net.exceptionOrNull()).isInstanceOf(VirgaError.Network::class.java)
        coEvery { engine.hasFiles(any(), any(), any()) } throws VirgaError.Auth("gdrive", "expired")
        val auth = runCatching { mirrorSourceProblem(engine, task(SyncDirection.DOWNLOAD), "/x") }
        assertThat(auth.exceptionOrNull()).isInstanceOf(VirgaError.Auth::class.java)
    }

    @Test
    fun `a sign-in error reported by rclone becomes a sign-in failure`() = runBlocking {
        coEvery { engine.hasFiles(any(), any(), any()) } throws
            VirgaError.Rclone(message = "oauth2: cannot fetch token: 401 Unauthorized")
        val auth = runCatching { mirrorSourceProblem(engine, task(SyncDirection.DOWNLOAD), "/x") }
        assertThat(auth.exceptionOrNull()).isInstanceOf(VirgaError.Auth::class.java)
    }

    @Test
    fun `access needed for a real folder depends on the Android version`() {
        val up = SyncDirection.UPLOAD
        val down = SyncDirection.DOWNLOAD
        // Android 11+: all-files access, nothing else counts.
        assertThat(realPathAccessProblem(30, allFilesAccess = false, readStorage = true, direction = up, move = false))
            .isEqualTo(NO_ALL_FILES_ACCESS_MESSAGE)
        assertThat(realPathAccessProblem(34, allFilesAccess = true, readStorage = false, direction = down, move = true)).isNull()
        // Android 8-10: an upload mirror needs only the storage read permission.
        assertThat(realPathAccessProblem(29, allFilesAccess = false, readStorage = true, direction = up, move = false)).isNull()
        assertThat(realPathAccessProblem(26, allFilesAccess = false, readStorage = false, direction = up, move = false))
            .isEqualTo(NO_READ_STORAGE_MESSAGE)
        // A move or a download mirror can't write there: choose the folder again.
        assertThat(realPathAccessProblem(29, allFilesAccess = false, readStorage = true, direction = up, move = true))
            .isEqualTo(CHOOSE_FOLDER_AGAIN_MESSAGE)
        assertThat(realPathAccessProblem(26, allFilesAccess = false, readStorage = true, direction = down, move = false))
            .isEqualTo(CHOOSE_FOLDER_AGAIN_MESSAGE)
        assertThat(CHOOSE_FOLDER_AGAIN_MESSAGE).doesNotContain("all-files")
    }

    @Test
    fun `delete limit defaults to 100, task value wins, extra config wins over both`() {
        assertThat(effectiveMaxDelete(task(SyncDirection.UPLOAD))).isEqualTo(100)
        assertThat(effectiveMaxDelete(task(SyncDirection.UPLOAD, maxDelete = 5))).isEqualTo(5)
        assertThat(effectiveMaxDelete(task(SyncDirection.UPLOAD, maxDelete = 5, extra = "MaxDelete=9"))).isEqualTo(9)
    }

    @Test
    fun `recognises rclone's delete-limit stop and words the message honestly`() {
        // rclone words every failed deletion this way; only the max-delete marker is the limit.
        assertThat(isMaxDeleteStop("failed to delete 7 files")).isFalse()
        assertThat(isMaxDeleteStop("remove x: permission denied")).isFalse()
        assertThat(isMaxDeleteStop("--max-delete threshold reached")).isTrue()
        assertThat(isMaxDeleteStop("couldn't connect")).isFalse()
        assertThat(isMaxDeleteStop(null)).isFalse()
        val msg = maxDeleteStopMessage(3)
        assertThat(msg).contains("limit of 3")
        assertThat(msg).contains("Max deletes before abort")
        assertThat(msg).contains("may already have been deleted")
    }

    @Test
    fun `staging failures are merged into the failed-file record once, capped`() {
        val failures = listOf(
            LocalStaging.StageFailure("a/b.jpg", "couldn't be read, file skipped"),
            LocalStaging.StageFailure("a/b.jpg", "again"),
        )
        val merged = mergeStagingFailures("x\terr", failures)
        assertThat(merged.lines()).containsExactly("x\terr", "a/b.jpg\tcouldn't be read, file skipped")
        val many = (1..150).map { LocalStaging.StageFailure("f$it", "r") }
        assertThat(mergeStagingFailures("", many).lines()).hasSize(SyncWorker.FAILED_FILES_CAP)
    }

    @Test
    fun `extra errors are added to the progress snapshot`() {
        assertThat(withExtraErrors(null, 0)).isNull()
        assertThat(withExtraErrors(null, 2)?.errors).isEqualTo(2)
    }
}
