package com.atmoq.workshop.model

import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

enum class SafetyLevel(val label: String, val severityRank: Int) {
    OPTIMAL("Good", 0),
    MODERATE("Elevated", 1),
    WARNING("Warning", 2),
    DANGER("Hazard", 3);

    companion object {
        fun fromInt(code: Int): SafetyLevel = when {
            code >= 3 -> DANGER
            code == 2 -> WARNING
            code == 1 -> MODERATE
            else -> OPTIMAL
        }
    }
}

enum class HistoryRange(val apiKey: String, val label: String) {
    TEN_MINUTES("10m", "10m"),
    ONE_HOUR("1h", "1h"),
    EIGHT_HOURS("8h", "8h")
}

enum class VibrationPattern(val label: String) {
    PULSE("Pulse"),
    URGENT_SOS("SOS"),
    CONTINUOUS("Sustain")
}

enum class ConnectionState(val label: String) {
    DISCONNECTED("Offline"),
    CONNECTING("Connecting"),
    CONNECTED("Live"),
    ERROR("Offline")
}

enum class BleSetupStage {
    WELCOME,
    SCANNING,
    CONNECTING_BLE,
    PERSONALIZE,
    MANUAL_IP
}

data class BleDiscoveredDevice(
    val name: String,
    val address: String,
    val rssi: Int
)

data class BleProvisionStatus(
    val state: String = "",
    val ip: String = "",
    val port: Int = 7000,
    val ssid: String = "",
    val name: String = "",
    val error: String = ""
)

data class TelemetrySample(
    val timestampMs: Long = System.currentTimeMillis(),
    val airQualityIndex: Int = 0,
    val vocPpm: Float = 0f,
    val gasRaw: Int = 0,
    val gasVoltage: Float = 0f,
    val gasBaselineVoltage: Float = 0.42f,
    val noiseDb: Float = 0f,
    val peakNoiseDb: Float = 0f,
    val micRmsVoltage: Float = 0f,
    val airLevel: SafetyLevel = SafetyLevel.OPTIMAL,
    val noiseLevel: SafetyLevel = SafetyLevel.OPTIMAL,
    val overallLevel: SafetyLevel = SafetyLevel.OPTIMAL,
    val buzzerActive: Boolean = false,
    val buzzerSnoozedSec: Int = 0,
    val warmingUp: Boolean = false,
    val warmupSecRemaining: Int = 0,
    val isMock: Boolean = false
)

data class HistoryPoint(
    val timestampMs: Long,
    val airQualityIndex: Int,
    val vocPpm: Float,
    val noiseDb: Float
)

data class DeviceConfig(
    val deviceName: String = "Main Workshop",
    val airWarningAqi: Int = 84,
    val airDangerAqi: Int = 120,
    val noiseWarningDb: Float = 78f,
    val noiseDangerDb: Float = 85f,
    val useVoltageDivider: Boolean = true,
    val micCalOffsetDb: Float = 0f,
    val buzzerEnabled: Boolean = true,
    val buzzerOnWarning: Boolean = false,
    val buzzerOnDanger: Boolean = true
) {
    fun withAirDangerLimit(limitAqi: Int): DeviceConfig {
        val clampedDanger = limitAqi.coerceIn(60, 250)
        return copy(
            airDangerAqi = clampedDanger,
            airWarningAqi = (clampedDanger * 0.7f).roundToInt().coerceAtLeast(35)
        )
    }

    fun withNoiseDangerLimit(limitDb: Float): DeviceConfig {
        val clampedDanger = limitDb.coerceIn(75f, 100f)
        return copy(
            noiseDangerDb = clampedDanger,
            noiseWarningDb = (clampedDanger - 7f).coerceAtLeast(60f)
        )
    }
}

data class NotificationPrefs(
    val notificationsEnabled: Boolean = true,
    val vibrationEnabled: Boolean = true,
    val vibrationPattern: VibrationPattern = VibrationPattern.URGENT_SOS,
    val alertOnWarning: Boolean = true,
    val alertOnDanger: Boolean = true,
    val backgroundMonitorEnabled: Boolean = true
)

data class WifiNetwork(
    val ssid: String,
    val signal: Int,
    val security: String,
    val inUse: Boolean
)

data class WifiStatus(
    val connected: Boolean = false,
    val ssid: String = "",
    val ip: String = "",
    val signal: Int = 0,
    val hotspotActive: Boolean = false,
    val hostname: String = "unoq"
)

data class DiscoveredDevice(
    val name: String,
    val ip: String,
    val port: Int,
    val ssid: String,
    val board: String
)

data class AlertEvent(
    val id: Long,
    val timestampMs: Long,
    val metricType: String,
    val level: SafetyLevel,
    val title: String,
    val detail: String,
    val peakValue: String
)

data class AtmoQUiState(
    val isPaired: Boolean = false,
    val pairedBleAddress: String? = null,
    val isBleConnected: Boolean = false,
    val bleStage: BleSetupStage = BleSetupStage.WELCOME,
    val bleDevices: List<BleDiscoveredDevice> = emptyList(),
    val bleProvisionStatus: BleProvisionStatus = BleProvisionStatus(),
    val bleError: String? = null,
    val isBleBusy: Boolean = false,
    val connectionState: ConnectionState = ConnectionState.DISCONNECTED,
    val statusMessage: String = "Waiting for pairing",
    val unoQHost: String = "",
    val unoQPort: Int = 7000,
    val telemetry: TelemetrySample = TelemetrySample(),
    val selectedRange: HistoryRange = HistoryRange.TEN_MINUTES,
    val history: List<HistoryPoint> = emptyList(),
    val deviceConfig: DeviceConfig = DeviceConfig(),
    val notificationPrefs: NotificationPrefs = NotificationPrefs(),
    val wifiStatus: WifiStatus = WifiStatus(),
    val alertLog: List<AlertEvent> = emptyList(),
    val activeHazardAcknowledged: Boolean = false,
    val toastMessage: String? = null
)

fun evaluateAirLevel(aqi: Int, config: DeviceConfig): SafetyLevel = when {
    aqi >= config.airDangerAqi -> SafetyLevel.DANGER
    aqi >= config.airWarningAqi -> SafetyLevel.WARNING
    aqi >= (config.airWarningAqi * 0.65f).roundToInt() -> SafetyLevel.MODERATE
    else -> SafetyLevel.OPTIMAL
}

fun evaluateNoiseLevel(db: Float, config: DeviceConfig): SafetyLevel = when {
    db >= config.noiseDangerDb -> SafetyLevel.DANGER
    db >= config.noiseWarningDb -> SafetyLevel.WARNING
    db >= (config.noiseWarningDb - 8f) -> SafetyLevel.MODERATE
    else -> SafetyLevel.OPTIMAL
}

fun computeCleanlinessScore(sample: TelemetrySample, config: DeviceConfig): Int {
    val airNorm = (sample.airQualityIndex.toFloat() / max(config.airDangerAqi, 40)).coerceIn(0f, 1.5f)
    val noiseOverBase = ((sample.noiseDb - 45f) / max(config.noiseDangerDb - 45f, 15f)).coerceIn(0f, 1.5f)
    val worstPenalty = max(airNorm * 0.78f, noiseOverBase * 0.78f)
    val combinedPenalty = (airNorm * 0.40f + noiseOverBase * 0.40f)
    val rawScore = 100f - max(worstPenalty, combinedPenalty) * 82f
    return rawScore.roundToInt().coerceIn(5, 100)
}

fun estimateSafeNoiseExposure(db: Float): String {
    if (db < 80f) return "Safe 8h+"
    val hours = 8.0 / 2.0.pow(((db - 85f) / 3f).toDouble())
    return when {
        hours >= 8.0 -> "Safe 8h"
        hours >= 1.0 -> String.format("%.1fh max", hours)
        hours * 60.0 >= 1.0 -> "${(hours * 60.0).roundToInt()}m max"
        else -> "<1m · Ear protection"
    }
}
