package app.lusk.virga.sync

import android.Manifest
import android.content.Context
import androidx.work.ListenableWorker
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.workDataOf
import app.lusk.virga.core.common.model.SyncDirection
import app.lusk.virga.core.common.model.SyncProgress
import app.lusk.virga.core.common.model.SyncTask
import app.lusk.virga.core.data.ConflictRepository
import app.lusk.virga.core.data.RemoteRepository
import app.lusk.virga.core.data.StatsRepository
import app.lusk.virga.core.data.SyncHistoryRepository
import app.lusk.virga.core.data.SyncTaskRepository
import app.lusk.virga.core.datastore.AppPreferences
import app.lusk.virga.core.datastore.PreferencesRepository
import app.lusk.virga.core.rclone.RcloneEngine
import com.google.common.truth.Truth.assertThat
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/**
 * Mirror and move of a real folder on Android 8 to 10 (SDK 26 and 29), with the REAL access
 * checks (nothing about permissions is overridden). There is no all-files access there, so
 * asking for it was impossible to satisfy.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 29])
class RealFolderAccessSdkTest {

    private lateinit var context: Context
    private val executor: SyncExecutor = mockk()
    private val engine: RcloneEngine = mockk(relaxed = true)
    private val taskRepository: SyncTaskRepository = mockk()
    private val historyRepository: SyncHistoryRepository = mockk(relaxed = true)
    private val staging: LocalStaging = mockk(relaxed = true)
    private val remoteRepository: RemoteRepository = mockk(relaxed = true)
    private val preferencesRepository: PreferencesRepository = mockk {
        every { preferences } returns flowOf(AppPreferences())
    }

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            androidx.work.Configuration.Builder().build(),
        )
        coEvery { historyRepository.startRun(any()) } returns RUN_ID
        coEvery { historyRepository.hasSucceeded(any()) } returns true
        coEvery { engine.listRemotes() } returns emptyList()
        coEvery { executor.run(any(), any(), any(), any(), any()) } returns flow { emit(done()) }
        // The empty-source check itself is covered elsewhere: here the source has files.
        coEvery { engine.hasFiles(any(), any(), any()) } returns true
    }

    private fun done() = SyncProgress(
        bytesTransferred = 1, totalBytes = 1, speedBytesPerSec = 0.0, transferredFiles = 1,
        totalFiles = 1, etaSeconds = null, errors = 0,
    )

    private fun task(direction: SyncDirection, mirror: Boolean = false, move: Boolean = false, source: String) = SyncTask(
        id = TASK_ID, name = "t", sourcePath = source, remoteName = "gdrive", remotePath = "/Backup",
        direction = direction, intervalMinutes = null, deleteExtraneous = mirror, deleteSource = move,
    )

    /** A worker whose access checks are the real ones. */
    private fun worker(task: SyncTask): SyncWorker {
        coEvery { taskRepository.getTask(TASK_ID) } returns task
        coEvery { staging.prepare(any(), any(), any()) } returns
            LocalStaging.StagedSource(localPath = task.sourcePath, isStaged = false)
        return TestListenableWorkerBuilder<SyncWorker>(context)
            .setInputData(workDataOf(SyncWorker.KEY_TASK_ID to TASK_ID))
            .setWorkerFactory(object : androidx.work.WorkerFactory() {
                override fun createWorker(
                    appContext: Context,
                    workerClassName: String,
                    workerParameters: WorkerParameters,
                ): ListenableWorker = object : SyncWorker(
                    appContext, workerParameters, executor, engine, taskRepository, historyRepository,
                    mockk<ConflictRepository>(relaxed = true), mockk<StatsRepository>(relaxed = true), staging,
                    mockk(relaxed = true), remoteRepository, preferencesRepository, mockk(relaxed = true),
                    mockk(relaxed = true),
                ) {
                    override fun anotherRunInFlight(taskId: Long): Boolean = false
                }
            })
            .build()
    }

    /** A real folder: the empty-source check reads it before asking rclone. */
    private val folder: String by lazy { File(context.cacheDir, "DCIM").apply { mkdirs() }.path }

    private fun grantStorageRead() = shadowOf(RuntimeEnvironment.getApplication())
        .grantPermissions(Manifest.permission.READ_EXTERNAL_STORAGE)

    @Test
    fun uploadMirror_withStorageReadPermission_runs() = runBlocking {
        grantStorageRead()
        val result = worker(task(SyncDirection.UPLOAD, mirror = true, source = folder)).doWork()

        assertThat(result).isEqualTo(ListenableWorker.Result.success())
        coVerify { executor.run(any(), any(), true, false, any()) }
    }

    @Test
    fun uploadMirror_withoutStorageReadPermission_isStoppedWithTheRightInstruction() = runBlocking {
        shadowOf(RuntimeEnvironment.getApplication()).denyPermissions(Manifest.permission.READ_EXTERNAL_STORAGE)
        val result = worker(task(SyncDirection.UPLOAD, mirror = true, source = folder)).doWork()

        assertThat(result).isEqualTo(ListenableWorker.Result.failure())
        coVerify(exactly = 0) { executor.run(any(), any(), any(), any(), any()) }
        coVerify { historyRepository.finishRun(RUN_ID, any(), any(), any(), any(), eq(NO_READ_STORAGE_MESSAGE), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun moveAndDownloadMirror_areStoppedAndToldToChooseTheFolderAgain() = runBlocking {
        grantStorageRead()
        val tasks = listOf(
            task(SyncDirection.UPLOAD, move = true, source = folder),
            task(SyncDirection.DOWNLOAD, mirror = true, source = folder),
        )
        for (t in tasks) {
            assertThat(worker(t).doWork()).isEqualTo(ListenableWorker.Result.failure())
        }
        coVerify(exactly = 0) { executor.run(any(), any(), any(), any(), any()) }
        coVerify(exactly = 2) { historyRepository.finishRun(RUN_ID, any(), any(), any(), any(), eq(CHOOSE_FOLDER_AGAIN_MESSAGE), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun noMessageOnTheseVersionsAsksForAllFilesAccess() {
        assertThat(CHOOSE_FOLDER_AGAIN_MESSAGE).doesNotContain("all-files")
        assertThat(NO_READ_STORAGE_MESSAGE).doesNotContain("all-files")
    }

    private companion object {
        const val TASK_ID = 1L
        const val RUN_ID = 99L
    }
}
