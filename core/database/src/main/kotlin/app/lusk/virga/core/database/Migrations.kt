package app.lusk.virga.core.database

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Schema 1 (v0.1.0) to schema 2. New columns take the entity defaults. `remotes` is
 * rebuilt to drop `displayName`, because DROP COLUMN needs a newer SQLite than minSdk has.
 */
internal val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        rebuildRemotes(db)
        addColumns(db)
        backfillRunDurations(db)
        replaceRunIndexes(db)
    }
}

private fun rebuildRemotes(db: SupportSQLiteDatabase) {
    db.execSQL(
        "CREATE TABLE `remotes_new` (`name` TEXT NOT NULL, `type` TEXT NOT NULL, " +
            "`needsReauth` INTEGER NOT NULL, PRIMARY KEY(`name`))",
    )
    db.execSQL(
        "INSERT INTO `remotes_new` (`name`, `type`, `needsReauth`) " +
            "SELECT `name`, `type`, 0 FROM `remotes`",
    )
    db.execSQL("DROP TABLE `remotes`")
    db.execSQL("ALTER TABLE `remotes_new` RENAME TO `remotes`")
}

private fun addColumns(db: SupportSQLiteDatabase) {
    val text = "TEXT NOT NULL DEFAULT ''"
    val zero = "INTEGER NOT NULL DEFAULT 0"
    val added = mapOf(
        "sync_tasks" to listOf(
            "minSize" to text,
            "maxSize" to text,
            "minAge" to text,
            "maxAge" to text,
            "deleteSource" to zero,
            "maxTransfer" to text,
            "maxRetries" to "INTEGER NOT NULL DEFAULT 3",
            "retryOnRclone" to zero,
            "backoffSeconds" to "INTEGER NOT NULL DEFAULT 30",
            "backoffExponential" to "INTEGER NOT NULL DEFAULT 1",
            "scheduleTimes" to text,
            "groupTag" to text,
            "sortOrder" to zero,
            "conflictResolve" to text,
            "conflictCheck" to zero,
        ),
        "sync_runs" to listOf(
            "failedFiles" to text,
            "remoteName" to text,
            "direction" to text,
            "durationMs" to zero,
            "metered" to zero,
        ),
        "conflicts" to listOf("conflictType" to text),
    )
    added.forEach { (table, columns) ->
        columns.forEach { (name, type) ->
            db.execSQL("ALTER TABLE `$table` ADD COLUMN `$name` $type")
        }
    }
}

/** History exports read the stored duration, so derive it for runs that already finished. */
private fun backfillRunDurations(db: SupportSQLiteDatabase) {
    db.execSQL(
        "UPDATE `sync_runs` SET `durationMs` = MAX(0, `endedAtEpochMs` - `startedAtEpochMs`) " +
            "WHERE `endedAtEpochMs` IS NOT NULL",
    )
}

private fun replaceRunIndexes(db: SupportSQLiteDatabase) {
    db.execSQL("DROP INDEX IF EXISTS `index_sync_runs_taskId`")
    db.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_sync_runs_taskId_startedAtEpochMs` " +
            "ON `sync_runs` (`taskId`, `startedAtEpochMs`)",
    )
    db.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_sync_runs_startedAtEpochMs` " +
            "ON `sync_runs` (`startedAtEpochMs`)",
    )
}
