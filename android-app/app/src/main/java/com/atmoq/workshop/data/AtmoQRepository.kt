package com.atmoq.workshop.data

import android.content.Context
import android.content.Intent
import com.atmoq.workshop.alerts.AlertNotificationManager
import com.atmoq.workshop.alerts.AtmoQMonitorService
import com.atmoq.workshop.alerts.VibrationAlertManager
import com.atmoq.workshop.model.AlertEvent
import com.atmoq.workshop.model.AtmoQUiState
import com.atmoq.workshop.model.BleSetupStage
import com.atmoq.workshop.model.ConnectionState
import com.atmoq.workshop.model.DeviceConfig
import com.atmoq.workshop.model.HistoryPoint
import com.atmoq.workshop.model.HistoryRange
import com.atmoq.workshop.model.NotificationPrefs
import com.atmoq.workshop.model.SafetyLevel
import com.atmoq.workshop.model.TelemetrySample
import com.atmoq.workshop.model.VibrationPattern
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class AtmoQRepository(
    private val context: Context,
    private val settingsStore: SettingsStore,
    private val apiClient: UnoQApiClient,
    private val bleManager: BleProvisioningManager,
    private val vibrationManager: VibrationAlertManager,
    private val notificationManager: AlertNotificationManager
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _uiState = MutableStateFlow(
        AtmoQUiState(
            isPaired = settingsStore.loadIsPaired(),
            pairedBleAddress = settingsStore.loadBleAddress(),
            unoQHost = settingsStore.loadUnoQHost(),
            unoQPort = settingsStore.loadUnoQPort(),
            deviceConfig = settingsStore.loadDeviceConfig(),
            notificationPrefs = settingsStore.loadNotificationPrefs(),
            alertLog = settingsStore.loadAlertLog()
        )
    )
    val uiState: StateFlow<AtmoQUiState> = _uiState.asStateFlow()

    private var streamJob: Job? = null
    private var httpStreamingActive = false
    private var lastAlertTriggerMs = 0L
    private var previousOverallLevel = SafetyLevel.OPTIMAL

    init {
        observeBleState()
        if (_uiState.value.isPaired) {
            _uiState.value.pairedBleAddress?.let { addr ->
                bleManager.ensureConnected(addr)
            }
            if (_uiState.value.unoQHost.isNotBlank()) {
                startTelemetryLoop()
            }
            ensureMonitorServiceState()
        }
    }

    private fun observeBleState() {
        scope.launch {
            bleManager.stage.collect { stage ->
                _uiState.update { it.copy(bleStage = stage) }
            }
        }
        scope.launch {
            bleManager.discoveredDevices.collect { devices ->
                _uiState.update { it.copy(bleDevices = devices) }
            }
        }
        scope.launch {
            bleManager.isConnected.collect { connected ->
                _uiState.update { cur ->
                    val nextConnState = when {
                        !cur.isPaired -> cur.connectionState
                        httpStreamingActive -> ConnectionState.CONNECTED
                        connected -> ConnectionState.CONNECTED
                        cur.unoQHost.isBlank() -> ConnectionState.CONNECTING
                        else -> cur.connectionState
                    }
                    cur.copy(
                        isBleConnected = connected,
                        connectionState = nextConnState,
                        statusMessage = if (nextConnState == ConnectionState.CONNECTED) "Live" else cur.statusMessage
                    )
                }
            }
        }
        scope.launch {
            bleManager.provisionStatus.collect { status ->
                _uiState.update { it.copy(bleProvisionStatus = status) }
                val reportedIp = status.ip.trim().takeIf { it.isNotEmpty() && it != "127.0.0.1" }
                val reportedPort = status.port.takeIf { it > 0 } ?: 7000
                if (reportedIp != null && _uiState.value.isPaired && _uiState.value.unoQHost != reportedIp) {
                    settingsStore.saveUnoQEndpoint(reportedIp, reportedPort)
                    _uiState.update { it.copy(unoQHost = reportedIp, unoQPort = reportedPort) }
                    startTelemetryLoop()
                }
            }
        }
        scope.launch {
            bleManager.telemetryFlow.collect { sample ->
                if (!_uiState.value.isPaired || httpStreamingActive) return@collect
                _uiState.update {
                    it.copy(
                        connectionState = ConnectionState.CONNECTED,
                        statusMessage = "Live"
                    )
                }
                val currentHistory = appendLivePoint(_uiState.value.history, sample)
                onNewTelemetry(sample, currentHistory)
            }
        }
        scope.launch {
            bleManager.isBusy.collect { busy ->
                _uiState.update { it.copy(isBleBusy = busy) }
            }
        }
        scope.launch {
            bleManager.errorMessage.collect { err ->
                _uiState.update { it.copy(bleError = err) }
            }
        }
    }

    private fun baseUrl(): String =
        apiClient.buildBaseUrl(_uiState.value.unoQHost, _uiState.value.unoQPort)

    // --- BLE Setup & Pairing Flow ---

    fun isBluetoothEnabled(): Boolean = bleManager.isBluetoothEnabled()

    fun setSetupStage(stage: BleSetupStage) = bleManager.setStage(stage)

    fun startBleScan() = bleManager.startScan()

    fun stopBleScan() = bleManager.stopScan()

    fun connectBleDevice(address: String) {
        settingsStore.saveBleAddress(address)
        _uiState.update { it.copy(pairedBleAddress = address) }
        bleManager.connectToDevice(address)
    }

    fun completeSetup(
        host: String,
        port: Int,
        deviceName: String,
        useVoltageDivider: Boolean,
        notificationsEnabled: Boolean,
        vibrationEnabled: Boolean
    ) {
        val cleanHost = host.trim().takeIf { it != "127.0.0.1" }.orEmpty()
        val hasBle = !_uiState.value.pairedBleAddress.isNullOrBlank()
        if (cleanHost.isEmpty() && !hasBle) {
            _uiState.update { it.copy(bleError = "Pair with AtmoQ over Bluetooth or enter its IP address.") }
            return
        }
        val cleanName = deviceName.trim().ifEmpty { "Main Workshop" }
        val updatedConfig = _uiState.value.deviceConfig.copy(
            deviceName = cleanName,
            useVoltageDivider = useVoltageDivider
        )
        val updatedNotif = _uiState.value.notificationPrefs.copy(
            notificationsEnabled = notificationsEnabled,
            vibrationEnabled = vibrationEnabled
        )

        // Push full config over BLE and keep BLE connection alive for telemetry/control
        bleManager.sendFullConfig(updatedConfig)

        settingsStore.saveUnoQEndpoint(cleanHost, port)
        settingsStore.saveDeviceConfig(updatedConfig)
        settingsStore.saveNotificationPrefs(updatedNotif)
        settingsStore.saveIsPaired(true)

        _uiState.update {
            it.copy(
                isPaired = true,
                unoQHost = cleanHost,
                unoQPort = port,
                connectionState = if (bleManager.isConnected.value) ConnectionState.CONNECTED else ConnectionState.CONNECTING,
                statusMessage = if (bleManager.isConnected.value) "Live" else "Connecting",
                deviceConfig = updatedConfig,
                notificationPrefs = updatedNotif,
                bleError = null
            )
        }

        if (cleanHost.isNotBlank()) {
            startTelemetryLoop()
            scope.launch {
                apiClient.updateConfig(baseUrl(), updatedConfig)
            }
        }
        ensureMonitorServiceState()
    }

    fun connectByIpManual(host: String, port: Int, onResult: (Boolean, String?) -> Unit) {
        val cleanHost = host.trim()
        if (cleanHost.isEmpty()) {
            onResult(false, "Please enter an IP address or hostname.")
            return
        }
        scope.launch {
            _uiState.update { it.copy(isBleBusy = true, bleError = null) }
            val url = apiClient.buildBaseUrl(cleanHost, port)
            val health = apiClient.getHealth(url)
            _uiState.update { it.copy(isBleBusy = false) }
            if (health.isSuccess) {
                val remoteCfg = apiClient.getConfig(url).getOrNull()
                if (remoteCfg != null) {
                    settingsStore.saveDeviceConfig(remoteCfg)
                    _uiState.update { it.copy(deviceConfig = remoteCfg) }
                }
                _uiState.update {
                    it.copy(
                        unoQHost = cleanHost,
                        unoQPort = port
                    )
                }
                bleManager.setStage(BleSetupStage.PERSONALIZE)
                onResult(true, null)
            } else {
                val msg = "Could not reach UNO Q at $cleanHost:$port"
                _uiState.update { it.copy(bleError = msg) }
                onResult(false, msg)
            }
        }
    }

    fun unpairDevice() {
        streamJob?.cancel()
        httpStreamingActive = false
        bleManager.stopScan()
        bleManager.disconnect()
        vibrationManager.cancel()
        notificationManager.clearHazardNotification()
        runCatching { AtmoQMonitorService.stop(context) }
        settingsStore.clearPairing()

        _uiState.update {
            it.copy(
                isPaired = false,
                pairedBleAddress = null,
                isBleConnected = false,
                unoQHost = "",
                connectionState = ConnectionState.DISCONNECTED,
                statusMessage = "Waiting for pairing",
                history = emptyList(),
                telemetry = TelemetrySample(),
                bleStage = BleSetupStage.WELCOME
            )
        }
    }

    // --- Live LAN Telemetry Loop (Automatically yields to BLE if offline) ---

    private fun startTelemetryLoop() {
        streamJob?.cancel()
        httpStreamingActive = false
        if (!_uiState.value.isPaired || _uiState.value.unoQHost.isBlank()) return

        streamJob = scope.launch {
            while (isActive && _uiState.value.isPaired && _uiState.value.unoQHost.isNotBlank()) {
                val url = baseUrl()
                if (!bleManager.isConnected.value) {
                    _uiState.update {
                        it.copy(
                            connectionState = ConnectionState.CONNECTING,
                            statusMessage = "Connecting"
                        )
                    }
                }

                val health = apiClient.getHealth(url)
                if (health.isFailure) {
                    httpStreamingActive = false
                    if (!bleManager.isConnected.value) {
                        _uiState.update {
                            it.copy(
                                connectionState = ConnectionState.ERROR,
                                statusMessage = "Reconnecting"
                            )
                        }
                        _uiState.value.pairedBleAddress?.let { bleManager.ensureConnected(it) }
                    }
                    delay(4000L)
                    continue
                }

                apiClient.getConfig(url).onSuccess { remoteCfg ->
                    settingsStore.saveDeviceConfig(remoteCfg)
                    _uiState.update { it.copy(deviceConfig = remoteCfg) }
                }
                apiClient.getWifiStatus(url).onSuccess { wifi ->
                    _uiState.update { it.copy(wifiStatus = wifi) }
                }
                refreshHistory()

                httpStreamingActive = true
                _uiState.update {
                    it.copy(
                        connectionState = ConnectionState.CONNECTED,
                        statusMessage = "Live"
                    )
                }

                var historyTick = 0
                apiClient.streamTelemetry(url)
                    .catch { httpStreamingActive = false }
                    .collect { sample ->
                        if (!_uiState.value.isPaired) return@collect
                        httpStreamingActive = true
                        val currentHistory = appendLivePoint(_uiState.value.history, sample)
                        onNewTelemetry(sample, currentHistory)
                        historyTick++
                        if (historyTick % 20 == 0) {
                            scope.launch { refreshHistory() }
                        }
                    }

                httpStreamingActive = false
                if (isActive && _uiState.value.isPaired) {
                    delay(1500L)
                }
            }
        }
    }

    private fun appendLivePoint(
        existing: List<HistoryPoint>,
        sample: TelemetrySample
    ): List<HistoryPoint> {
        val next = existing.toMutableList()
        next.add(
            HistoryPoint(
                timestampMs = sample.timestampMs,
                airQualityIndex = sample.airQualityIndex,
                vocPpm = sample.vocPpm,
                noiseDb = sample.noiseDb
            )
        )
        return if (next.size > 360) next.takeLast(360) else next
    }

    private fun onNewTelemetry(sample: TelemetrySample, updatedHistory: List<HistoryPoint>) {
        val prevLevel = previousOverallLevel
        val newLevel = sample.overallLevel
        previousOverallLevel = newLevel

        val shouldClearAck = newLevel.severityRank <= SafetyLevel.MODERATE.severityRank
        _uiState.update {
            it.copy(
                telemetry = sample,
                history = updatedHistory,
                activeHazardAcknowledged = if (shouldClearAck) false else it.activeHazardAcknowledged
            )
        }

        evaluateAndDispatchAlerts(sample, prevLevel)
    }

    private fun evaluateAndDispatchAlerts(sample: TelemetrySample, prevLevel: SafetyLevel) {
        val state = _uiState.value
        val prefs = state.notificationPrefs
        val level = sample.overallLevel

        val qualifies = (level == SafetyLevel.DANGER && prefs.alertOnDanger) ||
            (level == SafetyLevel.WARNING && prefs.alertOnWarning)

        if (!qualifies) return
        if (state.activeHazardAcknowledged && level.severityRank <= prevLevel.severityRank) return

        val now = System.currentTimeMillis()
        val escalated = level.severityRank > prevLevel.severityRank
        val cooldownElapsed = (now - lastAlertTriggerMs) >= 20_000L

        if (!escalated && !cooldownElapsed) return
        lastAlertTriggerMs = now

        val reasons = buildList {
            if (sample.airLevel.severityRank >= SafetyLevel.WARNING.severityRank) {
                add("Air ${sample.airQualityIndex} AQI")
            }
            if (sample.noiseLevel.severityRank >= SafetyLevel.WARNING.severityRank) {
                add("Noise ${String.format("%.1f", sample.noiseDb)} dB")
            }
        }
        val detail = "${reasons.joinToString(" · ")} — exceeds healthy workshop norms."
        val title = if (level == SafetyLevel.DANGER) "Workshop Hazard" else "Workshop Warning"

        if (prefs.vibrationEnabled) {
            vibrationManager.vibrateForAlert(level, prefs.vibrationPattern)
        }
        if (prefs.notificationsEnabled) {
            notificationManager.showHazardNotification(title, detail, level)
        }

        val metricType = when {
            sample.airLevel.severityRank >= 2 && sample.noiseLevel.severityRank >= 2 -> "Air & Noise"
            sample.airLevel.severityRank >= 2 -> "Air"
            else -> "Noise"
        }
        val peakVal = when (metricType) {
            "Air" -> "${sample.airQualityIndex} AQI"
            "Noise" -> "${String.format("%.1f", sample.noiseDb)} dB"
            else -> "${sample.airQualityIndex} AQI · ${String.format("%.0f", sample.noiseDb)} dB"
        }

        val event = AlertEvent(
            id = now,
            timestampMs = now,
            metricType = metricType,
            level = level,
            title = title,
            detail = detail,
            peakValue = peakVal
        )
        val updatedLog = (listOf(event) + state.alertLog).take(40)
        settingsStore.saveAlertLog(updatedLog)
        _uiState.update { it.copy(alertLog = updatedLog) }
    }

    fun selectHistoryRange(range: HistoryRange) {
        _uiState.update { it.copy(selectedRange = range) }
        if (_uiState.value.isPaired && _uiState.value.unoQHost.isNotBlank()) {
            scope.launch { refreshHistory() }
        }
    }

    private suspend fun refreshHistory() {
        val range = _uiState.value.selectedRange
        apiClient.getHistory(baseUrl(), range).onSuccess { pts ->
            if (pts.isNotEmpty()) {
                _uiState.update { it.copy(history = pts) }
            }
        }
    }

    fun updateDeviceConfig(newConfig: DeviceConfig) {
        settingsStore.saveDeviceConfig(newConfig)
        _uiState.update { it.copy(deviceConfig = newConfig) }

        if (!_uiState.value.isPaired) return
        val sentBle = bleManager.sendFullConfig(newConfig)
        if (_uiState.value.unoQHost.isNotBlank()) {
            scope.launch {
                val res = apiClient.updateConfig(baseUrl(), newConfig)
                _uiState.update {
                    it.copy(
                        toastMessage = if (res.isSuccess || sentBle) "Saved to UNO Q"
                        else "Saved locally (board offline)"
                    )
                }
            }
        } else {
            _uiState.update {
                it.copy(
                    toastMessage = if (sentBle) "Saved to UNO Q" else "Saved locally"
                )
            }
        }
    }

    fun updateNotificationPrefs(newPrefs: NotificationPrefs) {
        settingsStore.saveNotificationPrefs(newPrefs)
        _uiState.update { it.copy(notificationPrefs = newPrefs) }
    }

    fun setBackgroundMonitoring(enabled: Boolean) {
        val updated = _uiState.value.notificationPrefs.copy(backgroundMonitorEnabled = enabled)
        updateNotificationPrefs(updated)
        runCatching {
            if (enabled && notificationManager.hasNotificationPermission()) {
                AtmoQMonitorService.start(context)
            } else if (!enabled) {
                AtmoQMonitorService.stop(context)
            }
        }
    }

    fun ensureMonitorServiceState() {
        if (!_uiState.value.isPaired) return
        if (_uiState.value.notificationPrefs.backgroundMonitorEnabled &&
            notificationManager.hasNotificationPermission()
        ) {
            runCatching { AtmoQMonitorService.start(context) }
        }
    }

    fun isLiveUpdatesApiSupported(): Boolean = notificationManager.isLiveUpdatesApiSupported()

    fun canPostPromotedLiveUpdates(): Boolean = notificationManager.canPostPromotedLiveUpdates()

    fun buildManageLiveUpdatesIntent(): Intent = notificationManager.buildManageLiveUpdatesIntent()

    fun testPhoneVibration(pattern: VibrationPattern = _uiState.value.notificationPrefs.vibrationPattern) {
        vibrationManager.testPattern(pattern)
        _uiState.update { it.copy(toastMessage = "Testing ${pattern.label} vibration") }
    }

    fun hapticTick() {
        vibrationManager.hapticTick()
    }

    fun testBuzzer() {
        val sentBle = bleManager.sendBuzzerTest()
        if (_uiState.value.unoQHost.isNotBlank()) {
            scope.launch {
                val res = apiClient.testBuzzer(baseUrl())
                _uiState.update {
                    it.copy(
                        toastMessage = if (res.isSuccess || sentBle) "Buzzer beeped (D12)"
                        else "Board offline"
                    )
                }
            }
        } else {
            _uiState.update {
                it.copy(toastMessage = if (sentBle) "Buzzer beeped (D12)" else "Board offline")
            }
        }
    }

    fun snoozeBuzzer(minutes: Int = 5) {
        val sentBle = bleManager.sendBuzzerSnooze(minutes)
        if (_uiState.value.unoQHost.isNotBlank()) {
            scope.launch {
                val res = apiClient.snoozeBuzzer(baseUrl(), minutes)
                _uiState.update {
                    it.copy(
                        toastMessage = if (res.isSuccess || sentBle) "Buzzer snoozed ${minutes}m"
                        else "Board offline"
                    )
                }
            }
        } else {
            _uiState.update {
                it.copy(toastMessage = if (sentBle) "Buzzer snoozed ${minutes}m" else "Board offline")
            }
        }
    }

    fun calibrateAirBaseline() {
        val sentBle = bleManager.sendCalibrateAir()
        if (_uiState.value.unoQHost.isNotBlank()) {
            scope.launch {
                val res = apiClient.calibrateAir(baseUrl())
                _uiState.update {
                    it.copy(
                        toastMessage = if (res.isSuccess || sentBle) "Clean-air baseline updated"
                        else "Board offline"
                    )
                }
            }
        } else {
            _uiState.update {
                it.copy(toastMessage = if (sentBle) "Clean-air baseline updated" else "Board offline")
            }
        }
    }

    fun acknowledgeActiveHazard() {
        vibrationManager.cancel()
        notificationManager.clearHazardNotification()
        _uiState.update { it.copy(activeHazardAcknowledged = true) }
    }

    fun consumeToast() {
        _uiState.update { it.copy(toastMessage = null) }
    }
}
