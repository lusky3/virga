package app.lusk.virga.feature.sync

import app.lusk.virga.sync.SyncCondition
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class SyncConfirmMessageTest {

    private fun pending(count: Int, vararg conditions: SyncCondition) =
        PendingSync(List(count) { it + 1L }, conditions.toSet())

    @Test
    fun oneTaskSetToWifiOnly_namesWifi() {
        assertThat(confirmMessageRes(pending(1, SyncCondition.WIFI))).isEqualTo(R.string.sync_confirm_wifi_one)
    }

    @Test
    fun oneTaskSetToChargingOnly_namesCharging() {
        assertThat(confirmMessageRes(pending(1, SyncCondition.CHARGING)))
            .isEqualTo(R.string.sync_confirm_charging_one)
    }

    @Test
    fun oneTaskWithBothSettingsUnmet_namesBoth() {
        assertThat(confirmMessageRes(pending(1, SyncCondition.WIFI, SyncCondition.CHARGING)))
            .isEqualTo(R.string.sync_confirm_both_one)
    }

    @Test
    fun severalTasks_askOnceWithTheMatchingWording() {
        assertThat(confirmMessageRes(pending(3, SyncCondition.WIFI))).isEqualTo(R.string.sync_confirm_wifi_many)
        assertThat(confirmMessageRes(pending(3, SyncCondition.CHARGING)))
            .isEqualTo(R.string.sync_confirm_charging_many)
        assertThat(confirmMessageRes(pending(3, SyncCondition.WIFI, SyncCondition.CHARGING)))
            .isEqualTo(R.string.sync_confirm_both_many)
    }
}
