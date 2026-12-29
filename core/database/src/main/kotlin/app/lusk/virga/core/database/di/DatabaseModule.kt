package app.lusk.virga.core.database.di

import android.content.Context
import androidx.room.Room
import app.lusk.virga.core.database.MIGRATION_1_2
import app.lusk.virga.core.database.VirgaDatabase
import app.lusk.virga.core.database.dao.AppStatsDao
import app.lusk.virga.core.database.dao.ConflictDao
import app.lusk.virga.core.database.dao.RemoteDao
import app.lusk.virga.core.database.dao.SyncRunDao
import app.lusk.virga.core.database.dao.SyncTaskDao
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): VirgaDatabase =
        Room.databaseBuilder(context, VirgaDatabase::class.java, VirgaDatabase.NAME)
            // Upgrades need a real Migration so user data survives; a missing one fails
            // loudly. Don't add fallbackToDestructiveMigration(): Room's OnDowngrade call
            // below resets what it sets, depending on call order.
            .addMigrations(MIGRATION_1_2)
            .fallbackToDestructiveMigrationOnDowngrade(dropAllTables = true)
            .build()

    @Provides fun provideRemoteDao(db: VirgaDatabase): RemoteDao = db.remoteDao()
    @Provides fun provideSyncTaskDao(db: VirgaDatabase): SyncTaskDao = db.syncTaskDao()
    @Provides fun provideSyncRunDao(db: VirgaDatabase): SyncRunDao = db.syncRunDao()
    @Provides fun provideConflictDao(db: VirgaDatabase): ConflictDao = db.conflictDao()
    @Provides fun provideAppStatsDao(db: VirgaDatabase): AppStatsDao = db.appStatsDao()
}
