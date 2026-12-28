package app.lusk.virga.sync

import androidx.work.Constraints
import androidx.work.NetworkType
import app.lusk.virga.core.common.model.SyncTask

/**
 * Why a sync is being started. It decides which of the task's own settings apply.
 *
 * - [AUTOMATIC]: a folder change or a Wi-Fi / charging trigger. Follows every setting,
 *   including quiet hours.
 * - [REQUESTED]: the user asked for it from outside the app (widget, tile, shortcut,
 *   notification Retry). Follows the task's Wi-Fi, charging and storage settings and waits
 *   until they are met, but ignores quiet hours because the user asked.
 * - [OVERRIDE]: the user confirmed "sync now anyway" inside the app. Runs once without the
 *   Wi-Fi and charging settings; the task itself is not changed.
 */
enum class SyncOrigin { AUTOMATIC, REQUESTED, OVERRIDE }

/** A task setting that is not met right now. */
enum class SyncCondition { WIFI, CHARGING }

/** Tag on every one-off ("sync now") request, so waiting ones can be listed. */
internal const val TAG_MANUAL_RUN: String = "manualrun"

/** The first of the task's Wi-Fi / charging settings that the device does not meet, or null. */
internal fun unmetCondition(task: SyncTask, onUnmetered: Boolean, charging: Boolean): SyncCondition? = when {
    task.wifiOnly && !onUnmetered -> SyncCondition.WIFI
    task.requiresCharging && !charging -> SyncCondition.CHARGING
    else -> null
}

/** WorkManager constraints for a one-off sync started for [origin]. Storage is always required. */
internal fun SyncTask.constraintsFor(origin: SyncOrigin): Constraints {
    val override = origin == SyncOrigin.OVERRIDE
    return Constraints.Builder()
        .setRequiredNetworkType(if (wifiOnly && !override) NetworkType.UNMETERED else NetworkType.CONNECTED)
        .setRequiresCharging(requiresCharging && !override)
        .setRequiresStorageNotLow(true)
        .build()
}
