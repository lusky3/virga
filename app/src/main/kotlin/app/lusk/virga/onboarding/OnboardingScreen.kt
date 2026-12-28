package app.lusk.virga.onboarding

import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.lusk.virga.R
import app.lusk.virga.core.designsystem.theme.VirgaMotion
import app.lusk.virga.core.designsystem.theme.VirgaSpacing
import app.lusk.virga.core.designsystem.theme.rememberReduceMotion
import kotlinx.coroutines.launch

/**
 * Onboarding pager: welcome → storage → battery → (API 33+) notifications → first-remote.
 * Completing the final step persists the flag and navigates into the main app.
 *
 * @param onFinished Called when the user finishes onboarding via "Get started".
 * @param onAddFirstRemote Called when the user taps "Add your first remote" on the final
 *   page.  Caller should navigate to [AddRemoteRoute] via the pending-route mechanism.
 *   Defaults to no-op so callers that don't need it (e.g. tests) compile unchanged.
 */
@Composable
fun OnboardingScreen(
    onFinished: () -> Unit,
    onAddFirstRemote: () -> Unit = {},
    viewModel: OnboardingViewModel = hiltViewModel(),
) {
    val crashAvailable = app.lusk.virga.BuildConfig.CRASH_REPORTING_AVAILABLE
    val storagePresent = app.lusk.virga.BuildConfig.SDCARD_ACCESS_AVAILABLE
    val pages = buildOnboardingPages(crashAvailable, storagePresent)
    val notifPresent = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    val pageIndices = computePageIndices(storagePresent, notifPresent)
    // First-launch crash-reporting consent. Always starts off; only the switch on the
    // consent page turns it on. rememberSaveable so a rotation keeps the choice.
    var crashConsent by rememberSaveable { mutableStateOf(false) }

    val pagerState = rememberPagerState(pageCount = { pages.size })
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }

    val storageSettingsError = stringResource(R.string.onboarding_storage_settings_error)
    val batterySettingsError = stringResource(R.string.onboarding_battery_settings_error)

    // Track whether permissions are currently granted so we can reflect
    // granted vs still-needed after the user returns from system settings.
    // Not checked on builds without all-files access (Play): the page doesn't exist.
    var storageGranted by remember { mutableStateOf(!storagePresent || isStorageGranted(context)) }
    var batteryExempt by remember { mutableStateOf(isBatteryExempt(context)) }
    var notifGranted by remember { mutableStateOf(isNotifGranted(context)) }
    // Permission pages whose system intent we've already launched. Lets the user
    // return and see the status update instead of the page auto-advancing past
    // it; a second tap still proceeds so they're never trapped if they decline.
    var intentLaunchedPages by remember { mutableStateOf(emptySet<Int>()) }

    // Re-query permission state whenever the app resumes from the background.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                storageGranted = !storagePresent || isStorageGranted(context)
                batteryExempt = isBatteryExempt(context)
                notifGranted = isNotifGranted(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // On API <30 we ask for the legacy storage permission at runtime; on API
    // 30+ MES is not a runtime grant, so we hand the user to the system page.
    val readPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted -> storageGranted = granted }

    // POST_NOTIFICATIONS runtime permission (API 33+).
    val notifPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted -> notifGranted = granted }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        // safeDrawingPadding keeps the pager content, page indicator, and the
        // Back/Next/Get-started row clear of the status bar and the gesture/3-button
        // navigation bar (the screen is drawn edge-to-edge via enableEdgeToEdge).
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(VirgaSpacing.lg)) {
            HorizontalPager(
                state = pagerState,
                // Drive paging only via Back/Next — free swiping let users silently skip
                // the permission pages (storage/battery) without ever seeing the prompt.
                userScrollEnabled = false,
                modifier = Modifier.weight(1f).fillMaxWidth(),
            ) { pageIndex ->
                val page = pages[pageIndex]
                // Show a status hint on permission pages when already granted or still needed.
                val statusHint = when {
                    pageIndex == pageIndices.storage -> if (storageGranted) {
                        stringResource(R.string.onboarding_storage_granted)
                    } else {
                        stringResource(R.string.onboarding_storage_needed)
                    }
                    pageIndex == pageIndices.battery -> if (batteryExempt) {
                        stringResource(R.string.onboarding_battery_exempt)
                    } else {
                        stringResource(R.string.onboarding_battery_needed)
                    }
                    pageIndex == pageIndices.notif -> if (notifGranted) {
                        stringResource(R.string.onboarding_notif_granted)
                    } else {
                        stringResource(R.string.onboarding_notif_needed)
                    }
                    else -> null
                }
                if (page.isCrashConsent) {
                    CrashConsentPage(
                        title = page.title,
                        body = page.body,
                        enabled = crashConsent,
                        onToggle = { crashConsent = it },
                    )
                } else {
                    PageContent(title = page.title, body = page.body, statusHint = statusHint)
                }
            }

            PageIndicator(pageCount = pages.size, current = pagerState.currentPage)

            val page = pagerState.currentPage
            val isLastPage = page == pages.lastIndex
            val pageSatisfied = pageIsSatisfied(page, pageIndices,
                storageGranted, batteryExempt, notifGranted)
            // a11y-05: on permission pages, the first tap on an unsatisfied page
            // launches a system permission request instead of advancing, and the visible
            // button text says so.
            val willLaunchIntent = !pageSatisfied &&
                page !in intentLaunchedPages &&
                pageIndices.isPermissionPage(page)
            val actionLabel = permissionActionLabel(willLaunchIntent, page, pageIndices)

            // On a permission page nobody is forced to grant: this moves on without it.
            if (willLaunchIntent) {
                TextButton(
                    onClick = {
                        scope.launch { pagerState.animateScrollToPage(page + 1) }
                    },
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                ) { Text(stringResource(R.string.onboarding_btn_continue_without)) }
            }

            Row(
                Modifier.fillMaxWidth().padding(top = VirgaSpacing.md),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Back button hidden on first page.
                if (page > 0) {
                    TextButton(onClick = {
                        scope.launch { pagerState.animateScrollToPage(page - 1) }
                    }) { Text(stringResource(R.string.onboarding_btn_back)) }
                } else {
                    // Skip always means "no" to crash reporting, whatever the switch says.
                    TextButton(onClick = {
                        viewModel.completeOnboarding(crashReportingEnabled = false); onFinished()
                    }) { Text(stringResource(R.string.onboarding_btn_skip)) }
                }

                // On the final page: secondary "Get started" TextButton + primary CTA.
                if (isLastPage) {
                    TextButton(onClick = { viewModel.completeOnboarding(crashConsent); onFinished() }) {
                        Text(stringResource(R.string.onboarding_btn_get_started))
                    }
                }

                Button(
                    onClick = {
                        if (willLaunchIntent) {
                            val ok = launchPermissionRequest(page, pageIndices,
                                context, readPermissionLauncher::launch,
                                notifPermissionLauncher::launch)
                            if (!ok) {
                                scope.launch {
                                    snackbar.showSnackbar(
                                        if (page == pageIndices.storage) storageSettingsError
                                        else batterySettingsError,
                                    )
                                }
                            }
                            intentLaunchedPages = intentLaunchedPages + page
                        } else if (isLastPage) {
                            viewModel.completeOnboarding(crashConsent); onAddFirstRemote()
                        } else {
                            scope.launch { pagerState.animateScrollToPage(page + 1) }
                        }
                    },
                ) {
                    // The button says what it does: "Open ... settings" until the system
                    // page has been opened, then "Next".
                    Text(
                        actionLabel
                            ?: if (isLastPage) stringResource(R.string.onboarding_btn_add_first_remote)
                            else stringResource(R.string.onboarding_btn_next),
                    )
                }
            }
        }

        // Snackbar overlay for intent failure messages.
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            SnackbarHost(snackbar)
        }
    }
}

@Composable
private fun PageContent(title: String, body: String, statusHint: String? = null) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(VirgaSpacing.md),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(title, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
        Text(
            body,
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = VirgaSpacing.md),
        )
        statusHint?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = VirgaSpacing.sm),
            )
        }
    }
}

/**
 * Crash-reporting consent page (github/play only). Same layout as [PageContent] plus a
 * Switch the user toggles; it starts off in every flavor and the choice is persisted when onboarding completes.
 */
@Composable
private fun CrashConsentPage(
    title: String,
    body: String,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(VirgaSpacing.md),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(title, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
        Text(
            body,
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = VirgaSpacing.md),
        )
        Row(
            Modifier.fillMaxWidth().padding(top = VirgaSpacing.lg),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.onboarding_crash_toggle_label),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(1f),
            )
            Switch(checked = enabled, onCheckedChange = onToggle)
        }
    }
}

/**
 * Animated page indicator.
 *
 * a11y-04: the containing Row carries a "Page X of N" stateDescription and the
 * individual dots are cleared of semantics so TalkBack announces the row as a
 * single status element rather than N unlabelled tappable blobs.
 *
 * ui-12: the active dot animates its width and color.
 */
@Composable
private fun PageIndicator(pageCount: Int, current: Int) {
    val pageLabel = stringResource(R.string.onboarding_page_indicator, current + 1, pageCount)
    Row(
        Modifier
            .fillMaxWidth()
            .semantics { stateDescription = pageLabel },
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val reduceMotion = rememberReduceMotion()
        repeat(pageCount) { i ->
            val isActive = i == current
            val dotWidth by animateDpAsState(
                targetValue = if (isActive) 20.dp else 8.dp,
                // Use the shared list-enter token (220 ms, decelerate) so dot transitions
                // stay consistent with other short UI animations. Snap when reduce-motion is on.
                animationSpec = if (reduceMotion) snap() else VirgaMotion.listEnterTween(),
                label = "dotWidth",
            )
            val dotColor by animateColorAsState(
                targetValue = if (isActive) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.outlineVariant,
                animationSpec = if (reduceMotion) snap() else VirgaMotion.listEnterTween(),
                label = "dotColor",
            )
            Box(
                Modifier
                    .clearAndSetSemantics {}
                    .padding(horizontal = VirgaSpacing.xs)
                    .width(dotWidth)
                    .height(8.dp)
                    .background(color = dotColor, shape = CircleShape),
            )
        }
    }
}

private data class Page(val title: String, val body: String, val isCrashConsent: Boolean = false)

// Onboarding pages vary by distribution: F-Droid / GitHub builds get the storage
// ("All files access") page; Play Store builds have none, since they don't request
// MANAGE_EXTERNAL_STORAGE, and use Play-specific battery wording.
@Composable
private fun buildOnboardingPages(crashAvailable: Boolean, storagePresent: Boolean): List<Page> = buildList {
    val welcomeBody = stringResource(
        if (app.lusk.virga.BuildConfig.SDCARD_ACCESS_AVAILABLE) {
            R.string.onboarding_welcome_body_foss
        } else {
            R.string.onboarding_welcome_body_play
        },
    )
    add(Page(title = stringResource(R.string.onboarding_welcome_title), body = welcomeBody))
    // No storage page on the Play build: it has no all-files permission to ask for.
    if (storagePresent) {
        add(
            Page(
                title = stringResource(R.string.onboarding_storage_title),
                body = stringResource(R.string.onboarding_storage_body_foss),
            ),
        )
    }
    // The direct "allow background use" prompt isn't available on Play (see
    // openBatterySettings), so its page tells the user to use the settings list.
    val batteryBody = if (app.lusk.virga.BuildConfig.DISTRIBUTION == "play") {
        R.string.onboarding_battery_body_play
    } else {
        R.string.onboarding_battery_body
    }
    add(
        Page(
            title = stringResource(R.string.onboarding_battery_title),
            body = stringResource(batteryBody),
        ),
    )
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        add(
            Page(
                title = stringResource(R.string.onboarding_notif_title),
                body = stringResource(R.string.onboarding_notif_body),
            ),
        )
    }
    // Crash-reporting consent — only on builds that compile Sentry (github/play).
    if (crashAvailable) {
        add(
            Page(
                title = stringResource(R.string.onboarding_crash_title),
                body = stringResource(R.string.onboarding_crash_body),
                isCrashConsent = true,
            ),
        )
    }
    add(
        Page(
            title = stringResource(R.string.onboarding_first_remote_title),
            body = stringResource(R.string.onboarding_first_remote_body),
        ),
    )
}
