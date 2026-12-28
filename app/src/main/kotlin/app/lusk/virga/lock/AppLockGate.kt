package app.lusk.virga.lock

import androidx.compose.runtime.Composable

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
