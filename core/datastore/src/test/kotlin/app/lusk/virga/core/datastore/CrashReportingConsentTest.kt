package app.lusk.virga.core.datastore

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * Crash-reporting consent. Earlier versions saved "on" under `crash_reporting_enabled`
 * when the user tapped Skip without being asked, so that stored value must be ignored.
 */
class CrashReportingConsentTest {

    private val testScope = TestScope(UnconfinedTestDispatcher())

    @TempDir
    lateinit var tempDir: File

    private fun dataStore(): DataStore<Preferences> = PreferenceDataStoreFactory.create(
        scope = testScope,
        produceFile = { File(tempDir, "prefs.preferences_pb") },
    )

    @Test fun `crash reporting defaults to off`() = testScope.runTest {
        val repo = PreferencesRepository(dataStore())
        assertThat(repo.preferences.first().crashReportingEnabled).isFalse()
    }

    @Test fun `a yes saved by an earlier version is ignored`() = testScope.runTest {
        val store = dataStore()
        store.edit { it[booleanPreferencesKey("crash_reporting_enabled")] = true }
        val repo = PreferencesRepository(store)
        assertThat(repo.preferences.first().crashReportingEnabled).isFalse()
    }

    @Test fun `a choice made now is saved and read back`() = testScope.runTest {
        val repo = PreferencesRepository(dataStore())
        repo.setCrashReportingEnabled(true)
        assertThat(repo.preferences.first().crashReportingEnabled).isTrue()
        repo.setCrashReportingEnabled(false)
        assertThat(repo.preferences.first().crashReportingEnabled).isFalse()
    }
}
