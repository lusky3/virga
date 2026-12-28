package app.lusk.virga.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import androidx.core.content.getSystemService
import app.lusk.virga.core.common.model.SyncTask

/** Reads the device state the Wi-Fi-only and charging-only settings depend on. */
internal class DeviceConditions(private val context: Context) {

    fun onUnmeteredNetwork(): Boolean {
        val cm = context.getSystemService<ConnectivityManager>() ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    fun charging(): Boolean = context.getSystemService<BatteryManager>()?.isCharging == true

    fun unmet(task: SyncTask): Set<SyncCondition> = unmetConditions(task, onUnmeteredNetwork(), charging())
}
