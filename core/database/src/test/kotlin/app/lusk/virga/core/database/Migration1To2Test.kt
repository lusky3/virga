package app.lusk.virga.core.database

import android.content.Context
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import app.lusk.virga.core.database.di.DatabaseModule
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Upgrades a v0.1.0 (schema 1) database through the production builder, so both the
 * migration and its registration in [DatabaseModule] are exercised.
 */
@RunWith(RobolectricTestRunner::class)
class Migration1To2Test {

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        VirgaDatabase::class.java,
    )

    private lateinit var db: VirgaDatabase

    @Before
    fun upgradeSeededDatabase() {
        helper.createDatabase(VirgaDatabase.NAME, 1).use(::seed)
        db = DatabaseModule.provideDatabase(ApplicationProvider.getApplicationContext<Context>())
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun keeps_remotes() = runTest {
        val remote = db.remoteDao().observeAll().first().single()

        assertThat(remote.name).isEqualTo("gdrive")
        assertThat(remote.type).isEqualTo("drive")
        assertThat(remote.needsReauth).isFalse()
    }

    @Test
    fun keeps_tasks_and_fills_new_settings_with_defaults() = runTest {
        val task = db.syncTaskDao().observeAll().first().single()

        assertThat(task.name).isEqualTo("Photos")
        assertThat(task.intervalMinutes).isEqualTo(60)
        assertThat(task.bwLimitWifi).isEqualTo("1M")
        // Every column added in v2 must read back as the entity's own default.
        val defaults = task.copy(
            minSize = "", maxSize = "", minAge = "", maxAge = "",
            deleteSource = false, maxTransfer = "", maxRetries = 3, retryOnRclone = false,
            backoffSeconds = 30, backoffExponential = true, scheduleTimes = "",
            groupTag = "", sortOrder = 0, conflictResolve = "", conflictCheck = false,
        )
        assertThat(task).isEqualTo(defaults)
    }

    @Test
    fun keeps_run_history() = runTest {
        val run = db.syncRunDao().observeForTask(TASK_ID).first().single { it.id == 1L }

        assertThat(run.bytesTransferred).isEqualTo(2048)
        assertThat(run.failedFiles).isEmpty()
        assertThat(run.remoteName).isEmpty()
        assertThat(run.direction).isEmpty()
        assertThat(run.metered).isFalse()
    }

    @Test
    fun derives_duration_for_finished_runs_only() = runTest {
        val runs = db.syncRunDao().observeForTask(TASK_ID).first().associateBy { it.id }

        assertThat(runs.getValue(1).durationMs).isEqualTo(3000)
        assertThat(runs.getValue(2).durationMs).isEqualTo(0)
    }

    @Test
    fun keeps_conflicts_and_stats() = runTest {
        val conflict = db.conflictDao().observeUnresolved().first().single()

        assertThat(conflict.basePath).isEqualTo("Docs/report.txt")
        assertThat(conflict.conflictType).isEmpty()
        db.openHelper.readableDatabase.query("SELECT totalRuns FROM app_stats").use {
            assertThat(it.moveToFirst()).isTrue()
            assertThat(it.getInt(0)).isEqualTo(7)
        }
    }

    private fun seed(v1: SupportSQLiteDatabase) {
        v1.execSQL("INSERT INTO remotes (name, type, displayName) VALUES ('gdrive', 'drive', 'Drive')")
        v1.execSQL(
            "INSERT INTO sync_tasks (id, name, sourcePath, remoteName, remotePath, direction, " +
                "intervalMinutes, scheduleDaysMask, scheduleHour, scheduleMinute, filters, " +
                "bwLimitWifi, transfers, checkers, bufferSize, deleteExtraneous, wifiOnly, " +
                "requiresCharging, enabled, createdAtEpochMs, checksum, extraConfig) VALUES " +
                "($TASK_ID, 'Photos', '/sdcard/DCIM', 'gdrive', 'backup', 'UPLOAD', " +
                "60, 0, 9, 0, '', '1M', 4, 8, '16M', 0, 1, 0, 1, 1000, 0, '')",
        )
        v1.execSQL(
            "INSERT INTO sync_runs (id, taskId, startedAtEpochMs, endedAtEpochMs, status, " +
                "filesTransferred, bytesTransferred, errorCount) VALUES " +
                "(1, $TASK_ID, 5000, 8000, 'SUCCESS', 2, 2048, 0), " +
                "(2, $TASK_ID, 9000, NULL, 'RUNNING', 0, 0, 0)",
        )
        v1.execSQL(
            "INSERT INTO conflicts (id, taskId, remoteName, basePath, variant1Path, variant2Path, " +
                "variant1Size, variant2Size, detectedAtEpochMs, resolved) VALUES " +
                "(1, $TASK_ID, 'gdrive', 'Docs/report.txt', 'a', 'b', 1, 2, 6000, 0)",
        )
        v1.execSQL(
            "INSERT INTO app_stats (id, totalRuns, successfulRuns, failedRuns, " +
                "totalFilesTransferred, totalBytesTransferred, bytesUploaded, bytesDownloaded, " +
                "bytesTwoWay, totalSyncMillis, largestRunBytes, longestRunMillis, " +
                "currentStreakDays, longestStreakDays, lastSyncDayEpochDay) VALUES " +
                "(0, 7, 7, 0, 2, 2048, 2048, 0, 0, 10, 2048, 10, 1, 1, 100)",
        )
    }

    private companion object {
        const val TASK_ID = 3L
    }
}
