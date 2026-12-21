package com.atmoq.workshop

import android.app.Application
import android.content.Intent
import androidx.lifecycle.AndroidViewModel
import com.atmoq.workshop.model.AtmoQUiState
import com.atmoq.workshop.model.BleSetupStage
import com.atmoq.workshop.model.DeviceConfig
import com.atmoq.workshop.model.HistoryRange
import com.atmoq.workshop.model.NotificationPrefs
import com.atmoq.workshop.model.VibrationPattern
import kotlinx.coroutines.flow.StateFlow

class AtmoQViewModel(application: Application) : AndroidViewModel(application) {
    private val repo = (application as AtmoQApplication).repository
    val uiState: StateFlow<AtmoQUiState> = repo.uiState

    fun isBluetoothEnabled(): Boolean = repo.isBluetoothEnabled()
    fun setSetupStage(stage: BleSetupStage) = repo.setSetupStage(stage)
    fun startBleScan() = repo.startBleScan()
    fun stopBleScan() = repo.stopBleScan()
    fun connectBleDevice(address: String) = repo.connectBleDevice(address)
    fun connectByIpManual(host: String, port: Int, onResult: (Boolean, String?) -> Unit) =
        repo.connectByIpManual(host, port, onResult)

    fun completeSetup(
        host: String,
        port: Int,
        deviceName: String,
        useVoltageDivider: Boolean,
        notificationsEnabled: Boolean,
        vibrationEnabled: Boolean
    ) = repo.completeSetup(
        host = host,
        port = port,
        deviceName = deviceName,
        useVoltageDivider = useVoltageDivider,
        notificationsEnabled = notificationsEnabled,
        vibrationEnabled = vibrationEnabled
    )

    fun unpairDevice() = repo.unpairDevice()

    fun selectHistoryRange(range: HistoryRange) = repo.selectHistoryRange(range)
    fun updateDeviceConfig(cfg: DeviceConfig) = repo.updateDeviceConfig(cfg)
    fun updateNotificationPrefs(prefs: NotificationPrefs) = repo.updateNotificationPrefs(prefs)
    fun setBackgroundMonitoring(enabled: Boolean) = repo.setBackgroundMonitoring(enabled)
    fun ensureMonitorServiceState() = repo.ensureMonitorServiceState()
    fun isLiveUpdatesApiSupported(): Boolean = repo.isLiveUpdatesApiSupported()
    fun canPostPromotedLiveUpdates(): Boolean = repo.canPostPromotedLiveUpdates()
    fun buildManageLiveUpdatesIntent(): Intent = repo.buildManageLiveUpdatesIntent()
    fun testPhoneVibration(pattern: VibrationPattern) = repo.testPhoneVibration(pattern)
    fun hapticTick() = repo.hapticTick()

    fun testBuzzer() = repo.testBuzzer()
    fun snoozeBuzzer(minutes: Int = 5) = repo.snoozeBuzzer(minutes)
    fun calibrateAirBaseline() = repo.calibrateAirBaseline()
    fun acknowledgeHazard() = repo.acknowledgeActiveHazard()
    fun consumeToast() = repo.consumeToast()
}
