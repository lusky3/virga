package app.lusk.virga.feature.sync

import androidx.annotation.StringRes
import app.lusk.virga.core.common.model.SyncTask
import app.lusk.virga.sync.SyncCondition
import app.lusk.virga.sync.SyncOrigin
import app.lusk.virga.sync.SyncScheduler
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** A sync the user started inside the app that needs a yes first: [conditions] are not met. */
data class PendingSync(
    val taskIds: List<Long>,
    val conditions: Set<SyncCondition>,
) {
    val many: Boolean get() = taskIds.size > 1
}

/** The question asked for [pending], in plain words naming the unmet setting. */
@StringRes
internal fun confirmMessageRes(pending: PendingSync): Int {
    val wifi = SyncCondition.WIFI in pending.conditions
    val charging = SyncCondition.CHARGING in pending.conditions
    return when {
        wifi && charging -> R.string.sync_confirm_both_many
        wifi && pending.many -> R.string.sync_confirm_wifi_many
        wifi -> R.string.sync_confirm_wifi_one
        pending.many -> R.string.sync_confirm_charging_many
        else -> R.string.sync_confirm_charging_one
    }
}

/**
 * The "ask first" step for syncs started inside the app. When any of the tasks has a
 * Wi-Fi-only or charging-only setting the device does not meet, [needsConfirmation] holds
 * the sync in [pending] (one question for the whole batch) and the screen asks. [confirm]
 * runs it once without those settings; the settings themselves are never changed.
 */
internal class SyncConfirmGate(private val scheduler: SyncScheduler) {

    private val _pending = MutableStateFlow<PendingSync?>(null)
    val pending: StateFlow<PendingSync?> = _pending.asStateFlow()

    /** True when the user has to be asked; the question is then in [pending]. */
    fun needsConfirmation(tasks: List<SyncTask>): Boolean {
        val unmet = tasks.mapNotNull { scheduler.unmetCondition(it) }.toSet()
        if (unmet.isEmpty()) return false
        _pending.value = PendingSync(tasks.map { it.id }, unmet)
        return true
    }

    fun dismiss() {
        _pending.value = null
    }

    /** Runs the pending sync once, ignoring Wi-Fi and charging settings. Returns how many were started. */
    suspend fun confirm(): Int {
        val ids = _pending.value?.taskIds ?: return 0
        _pending.value = null
        ids.forEach { scheduler.syncNow(it, SyncOrigin.OVERRIDE) }
        return ids.size
    }
}
