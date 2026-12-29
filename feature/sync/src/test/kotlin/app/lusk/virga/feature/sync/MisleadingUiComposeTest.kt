package app.lusk.virga.feature.sync

import android.content.Context
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.paging.PagingData
import androidx.test.core.app.ApplicationProvider
import app.lusk.virga.core.common.model.Conflict
import app.lusk.virga.core.common.model.LifetimeStats
import app.lusk.virga.core.common.model.NamedSyncRun
import app.lusk.virga.core.common.model.SyncDirection
import app.lusk.virga.core.common.model.SyncTask
import app.lusk.virga.core.data.ConflictRepository
import app.lusk.virga.core.data.ConflictType
import app.lusk.virga.core.data.StatsRepository
import app.lusk.virga.core.data.SyncHistoryRepository
import app.lusk.virga.core.data.SyncTaskRepository
import app.lusk.virga.core.designsystem.theme.VirgaTheme
import app.lusk.virga.sync.SyncProgressMonitor
import app.lusk.virga.sync.SyncScheduler
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private const val SEARCH_HINT = "Search tasks…"
private const val CLEAR_FILTERS_LABEL = "Clear filters"
private const val FAILING_FILTER_LABEL = "Failing"
private const val TASK_NAME = "DCIM backup"
private const val MORE_OPTIONS_CD = "More options"
private const val CLEAR_HISTORY_LABEL = "Clear history"
private const val CLEAR_HISTORY_TITLE = "Clear all sync history?"
private const val CLEAR_HISTORY_BODY = "All sync history will be permanently removed. This cannot be undone."
private const val DISMISS_LABEL = "Dismiss"

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class MisleadingUiComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleTask() = SyncTask(
        id = 1L,
        name = TASK_NAME,
        sourcePath = "/storage/emulated/0/DCIM",
        remoteName = "gdrive",
        remotePath = "/Backup/DCIM",
        direction = SyncDirection.UPLOAD,
        intervalMinutes = 60,
    )

    private fun syncTasksViewModel(tasksFlow: Flow<List<SyncTask>>): SyncTasksViewModel {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val taskRepo: SyncTaskRepository = mockk(relaxed = true) { every { tasks } returns tasksFlow }
        val historyRepo: SyncHistoryRepository = mockk(relaxed = true) { every { recentRuns } returns flowOf(emptyList()) }
        val conflictRepo: ConflictRepository = mockk(relaxed = true) { every { unresolved } returns flowOf(emptyList()) }
        val statsRepo: StatsRepository = mockk(relaxed = true) { every { stats } returns flowOf(LifetimeStats()) }
        val scheduler: SyncScheduler = mockk(relaxed = true)
        val monitor: SyncProgressMonitor = mockk(relaxed = true) {
            every { progressFor(any()) } returns flowOf(null)
            every { waitingTaskIds() } returns flowOf(emptySet())
            every { retryingTaskIds() } returns kotlinx.coroutines.flow.flowOf(emptySet())
        }
        return SyncTasksViewModel(context, taskRepo, historyRepo, conflictRepo, statsRepo, scheduler, monitor)
    }

    @Test
    fun syncTasksScreen_filteredToZeroMatches_keepsSearchBarAndClearsFilters() {
        val vm = syncTasksViewModel(flowOf(listOf(sampleTask())))
        composeRule.setContent {
            VirgaTheme {
                Surface(Modifier.fillMaxSize()) {
                    SyncTasksScreen(
                        onAddTask = {},
                        onOpenTask = {},
                        onEditTask = {},
                        onOpenHistory = {},
                        onOpenConflicts = {},
                        viewModel = vm,
                    )
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(TASK_NAME).assertIsDisplayed()

        // Filter to Failing (no runs failed -> zero matches).
        composeRule.onNodeWithText(FAILING_FILTER_LABEL).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(SEARCH_HINT).assertIsDisplayed()
        composeRule.onNodeWithText(FAILING_FILTER_LABEL).assertIsDisplayed()
        composeRule.onNodeWithText("No matching tasks").assertIsDisplayed()
        composeRule.onNodeWithText(CLEAR_FILTERS_LABEL).assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(TASK_NAME).assertIsDisplayed()
    }

    @Test
    fun syncTasksScreen_whileLoading_keepsSearchBarHidden() {
        // Unemitted SharedFlow keeps state.loading == true.
        val pendingTasks = MutableSharedFlow<List<SyncTask>>()
        val vm = syncTasksViewModel(pendingTasks)
        composeRule.setContent {
            VirgaTheme {
                Surface(Modifier.fillMaxSize()) {
                    SyncTasksScreen(
                        onAddTask = {},
                        onOpenTask = {},
                        onEditTask = {},
                        onOpenHistory = {},
                        onOpenConflicts = {},
                        viewModel = vm,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(SEARCH_HINT).assertDoesNotExist()
        composeRule.onNodeWithText("No sync tasks yet").assertDoesNotExist()
    }

    @Test
    fun syncHistoryScreen_clearHistory_requiresConfirmationBeforeClearing() {
        val historyRepo: SyncHistoryRepository = mockk(relaxed = true) {
            every { distinctTaskIds } returns MutableStateFlow(emptyList())
            every { recentRuns } returns flowOf(emptyList())
            every { pagedRuns(any(), any(), any()) } returns flowOf(PagingData.empty<NamedSyncRun>())
        }
        val taskRepo: SyncTaskRepository = mockk(relaxed = true) { every { tasks } returns flowOf(emptyList()) }
        val scheduler: SyncScheduler = mockk(relaxed = true)
        val vm = SyncHistoryViewModel(historyRepo, taskRepo, scheduler)
        composeRule.setContent {
            VirgaTheme {
                Surface(Modifier.fillMaxSize()) {
                    SyncHistoryScreen(onBack = {}, onOpenRun = {}, viewModel = vm)
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription(MORE_OPTIONS_CD).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(CLEAR_HISTORY_LABEL).performClick()
        composeRule.waitForIdle()

        // Dialog appears and clearAll has NOT been called yet.
        composeRule.onNodeWithText(CLEAR_HISTORY_TITLE).assertIsDisplayed()
        composeRule.onNodeWithText(CLEAR_HISTORY_BODY).assertIsDisplayed()
        coVerify(exactly = 0) { historyRepo.clearAll() }

        // Cancel dismisses without clearing.
        composeRule.onNodeWithText("Cancel").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(CLEAR_HISTORY_TITLE).assertDoesNotExist()
        coVerify(exactly = 0) { historyRepo.clearAll() }

        // Confirm clears history once.
        composeRule.onNodeWithContentDescription(MORE_OPTIONS_CD).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(CLEAR_HISTORY_LABEL).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(CLEAR_HISTORY_LABEL).performClick()
        composeRule.waitForIdle()

        coVerify(exactly = 1) { historyRepo.clearAll() }
    }

    @Test
    fun conflictsScreen_oneWayAdvisory_showsDismissButtonAndCallsRepositoryDismiss() {
        val advisory = Conflict(
            id = 42L,
            taskId = 1L,
            remoteName = "gdrive",
            basePath = ConflictType.ONE_WAY_ADVISORY_BASE,
            variant1Path = "",
            variant2Path = "",
            variant1Size = 3L,
            variant2Size = 0L,
            conflictType = ConflictType.ONE_WAY,
            detectedAtEpochMs = 0L,
        )
        val repo: ConflictRepository = mockk(relaxed = true) {
            every { unresolved } returns flowOf(listOf(advisory))
            coEvery { dismiss(any()) } returns Result.success(Unit)
        }
        val vm = ConflictsViewModel(repo)
        composeRule.setContent {
            VirgaTheme {
                Surface(Modifier.fillMaxSize()) {
                    ConflictsScreen(onBack = {}, viewModel = vm)
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Keep local").assertDoesNotExist()
        composeRule.onNodeWithText("Keep remote").assertDoesNotExist()
        composeRule.onNodeWithText("Keep both").assertDoesNotExist()
        composeRule.onNodeWithText(DISMISS_LABEL).assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        coVerify(exactly = 1) { repo.dismiss(advisory) }
    }
}
