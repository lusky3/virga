package app.lusk.virga.sync

import app.lusk.virga.core.common.model.SyncDirection
import app.lusk.virga.core.common.model.SyncTask
import app.lusk.virga.core.common.model.FileItem
import app.lusk.virga.core.rclone.RcloneEngine
import com.google.common.truth.Truth.assertThat
import io.mockk.coEvery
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

    @Test
    fun `upload mirror from an empty folder is stopped`(@TempDir dir: File) = runBlocking {
        val msg = mirrorSourceProblem(engine, task(SyncDirection.UPLOAD), dir.path)
        assertThat(msg).contains("empty")
        assertThat(msg).contains("before deleting anything")
    }

    @Test
    fun `upload mirror from a folder with only empty subfolders is stopped`(@TempDir dir: File) = runBlocking {
        File(dir, "a/b").mkdirs()
        assertThat(mirrorSourceProblem(engine, task(SyncDirection.UPLOAD), dir.path)).isNotNull()
    }

    @Test
    fun `upload mirror from a missing folder is stopped as unreadable`(@TempDir dir: File) = runBlocking {
        val msg = mirrorSourceProblem(engine, task(SyncDirection.UPLOAD), File(dir, "gone").path)
        assertThat(msg).contains("Can't read")
    }

    @Test
    fun `upload mirror with a file nested in a subfolder may go on`(@TempDir dir: File) = runBlocking {
        File(dir, "a/b").mkdirs()
        File(dir, "a/b/photo.jpg").writeText("x")
        assertThat(mirrorSourceProblem(engine, task(SyncDirection.UPLOAD), dir.path)).isNull()
    }

    @Test
    fun `download mirror from an empty cloud folder is stopped`() = runBlocking {
        coEvery { engine.listDir("gdrive:", "Backup") } returns emptyList()
        val msg = mirrorSourceProblem(engine, task(SyncDirection.DOWNLOAD), "/x")
        assertThat(msg).contains("cloud folder is empty")
    }

    @Test
    fun `download mirror from an unreadable cloud folder is stopped`() = runBlocking {
        coEvery { engine.listDir(any(), any()) } throws java.io.IOException("offline")
        val msg = mirrorSourceProblem(engine, task(SyncDirection.DOWNLOAD), "/x")
        assertThat(msg).contains("Couldn't read the cloud folder")
    }

    @Test
    fun `download mirror from a cloud folder with files may go on`() = runBlocking {
        coEvery { engine.listDir("gdrive:", "Backup") } returns
            listOf(FileItem(name = "a", path = "a", isDir = false, size = 1L, modTimeEpochMs = null, mimeType = null))
        assertThat(mirrorSourceProblem(engine, task(SyncDirection.DOWNLOAD), "/x")).isNull()
    }

    @Test
    fun `delete limit defaults to 100, task value wins, extra config wins over both`() {
        assertThat(effectiveMaxDelete(task(SyncDirection.UPLOAD))).isEqualTo(100)
        assertThat(effectiveMaxDelete(task(SyncDirection.UPLOAD, maxDelete = 5))).isEqualTo(5)
        assertThat(effectiveMaxDelete(task(SyncDirection.UPLOAD, maxDelete = 5, extra = "MaxDelete=9"))).isEqualTo(9)
    }

    @Test
    fun `recognises rclone's delete-limit stop and words the message honestly`() {
        assertThat(isMaxDeleteStop("failed to delete 7 files")).isTrue()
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
