package app.lusk.virga.lock

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.fragment.app.FragmentActivity
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/**
 * Shows the biometric/device-credential prompt via [BiometricGate].
 *
 * Fail-open: if the device can no longer authenticate (no enrolled biometric or
 * PIN/pattern/password), [AppLockViewModel.markUnlocked] is called immediately
 * rather than leaving the user permanently locked out. This is intentional:
 * app-lock is a UI convenience only; data is already encrypted at rest by rclone.
 */
fun promptUnlock(activity: FragmentActivity, vm: AppLockViewModel) {
    if (BiometricGate.canAuthenticate(activity)) {
        BiometricGate.authenticate(
            activity = activity,
            onSuccess = { vm.markUnlocked() },
            onError = { /* stay locked; user can tap Unlock again */ },
        )
    } else {
        vm.markUnlocked()
    }
}

/**
 * Hides [content] behind the app-lock screen for entry points that run outside
 * [app.lusk.virga.MainActivity] (share screen, widget setup, "Sync all" shortcut).
 *
 * Each such activity has its own [AppLockViewModel], so it asks for unlock every
 * time it is opened; with App Lock off the content shows straight away.
 */
@Composable
fun AppLockGate(activity: FragmentActivity, content: @Composable () -> Unit) {
    val vm: AppLockViewModel = hiltViewModel()
    val locked by vm.locked.collectAsStateWithLifecycle()
    val resolved by vm.resolved.collectAsStateWithLifecycle()
    AppLockGateContent(
        resolved = resolved,
        locked = locked,
        onUnlock = { promptUnlock(activity, vm) },
        content = content,
    )
}

/** Stateless gate: nothing until the preference is known, then the lock screen or [content]. */
@Composable
internal fun AppLockGateContent(
    resolved: Boolean,
    locked: Boolean,
    onUnlock: () -> Unit,
    content: @Composable () -> Unit,
) {
    when {
        !resolved -> Unit
        locked -> LockScreen(onUnlock = onUnlock)
        else -> content()
    }
}
