package com.atmoq.workshop.data

import android.content.Context
import com.atmoq.workshop.model.AlertEvent
import com.atmoq.workshop.model.DeviceConfig
import com.atmoq.workshop.model.NotificationPrefs
import com.atmoq.workshop.model.SafetyLevel
import com.atmoq.workshop.model.VibrationPattern
import org.json.JSONArray
import org.json.JSONObject

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("atmoq_prefs_v2", Context.MODE_PRIVATE)

    fun loadIsPaired(): Boolean = prefs.getBoolean(KEY_PAIRED, false)

    fun saveIsPaired(paired: Boolean) {
        prefs.edit().putBoolean(KEY_PAIRED, paired).apply()
    }

    fun loadBleAddress(): String? = prefs.getString(KEY_BLE_ADDR, null)

    fun saveBleAddress(address: String?) {
        prefs.edit().putString(KEY_BLE_ADDR, address).apply()
    }

    fun loadUnoQHost(): String = prefs.getString(KEY_HOST, "") ?: ""
    fun loadUnoQPort(): Int = prefs.getInt(KEY_PORT, 7000)

    fun saveUnoQEndpoint(host: String, port: Int) {
        prefs.edit()
            .putString(KEY_HOST, host.trim())
            .putInt(KEY_PORT, port.coerceIn(1, 65535))
            .apply()
    }

    fun loadDeviceConfig(): DeviceConfig {
        return DeviceConfig(
            deviceName = prefs.getString(KEY_DEV_NAME, "Main Workshop") ?: "Main Workshop",
            airWarningAqi = prefs.getInt(KEY_AIR_WARN, 84),
            airDangerAqi = prefs.getInt(KEY_AIR_DANGER, 120),
            noiseWarningDb = prefs.getFloat(KEY_NOISE_WARN, 78f),
            noiseDangerDb = prefs.getFloat(KEY_NOISE_DANGER, 85f),
            useVoltageDivider = prefs.getBoolean(KEY_DIVIDER, true),
            micCalOffsetDb = prefs.getFloat(KEY_MIC_OFFSET, 0f),
            buzzerEnabled = prefs.getBoolean(KEY_BUZZER_ENABLED, true),
            buzzerOnWarning = prefs.getBoolean(KEY_BUZZER_WARN, false),
            buzzerOnDanger = prefs.getBoolean(KEY_BUZZER_DANGER, true)
        )
    }

    fun saveDeviceConfig(cfg: DeviceConfig) {
        prefs.edit()
            .putString(KEY_DEV_NAME, cfg.deviceName)
            .putInt(KEY_AIR_WARN, cfg.airWarningAqi)
            .putInt(KEY_AIR_DANGER, cfg.airDangerAqi)
            .putFloat(KEY_NOISE_WARN, cfg.noiseWarningDb)
            .putFloat(KEY_NOISE_DANGER, cfg.noiseDangerDb)
            .putBoolean(KEY_DIVIDER, cfg.useVoltageDivider)
            .putFloat(KEY_MIC_OFFSET, cfg.micCalOffsetDb)
            .putBoolean(KEY_BUZZER_ENABLED, cfg.buzzerEnabled)
            .putBoolean(KEY_BUZZER_WARN, cfg.buzzerOnWarning)
            .putBoolean(KEY_BUZZER_DANGER, cfg.buzzerOnDanger)
            .apply()
    }

    fun loadNotificationPrefs(): NotificationPrefs {
        val patternName = prefs.getString(KEY_VIB_PATTERN, VibrationPattern.URGENT_SOS.name)
            ?: VibrationPattern.URGENT_SOS.name
        val pattern = runCatching { VibrationPattern.valueOf(patternName) }
            .getOrDefault(VibrationPattern.URGENT_SOS)
        return NotificationPrefs(
            notificationsEnabled = prefs.getBoolean(KEY_NOTIF_ENABLED, true),
            vibrationEnabled = prefs.getBoolean(KEY_VIB_ENABLED, true),
            vibrationPattern = pattern,
            alertOnWarning = prefs.getBoolean(KEY_ALERT_WARN, true),
            alertOnDanger = prefs.getBoolean(KEY_ALERT_DANGER, true),
            backgroundMonitorEnabled = prefs.getBoolean(KEY_BG_MONITOR, true)
        )
    }

    fun saveNotificationPrefs(np: NotificationPrefs) {
        prefs.edit()
            .putBoolean(KEY_NOTIF_ENABLED, np.notificationsEnabled)
            .putBoolean(KEY_VIB_ENABLED, np.vibrationEnabled)
            .putString(KEY_VIB_PATTERN, np.vibrationPattern.name)
            .putBoolean(KEY_ALERT_WARN, np.alertOnWarning)
            .putBoolean(KEY_ALERT_DANGER, np.alertOnDanger)
            .putBoolean(KEY_BG_MONITOR, np.backgroundMonitorEnabled)
            .apply()
    }

    fun loadAlertLog(): List<AlertEvent> {
        val raw = prefs.getString(KEY_ALERT_LOG, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    add(
                        AlertEvent(
                            id = obj.getLong("id"),
                            timestampMs = obj.getLong("ts"),
                            metricType = obj.getString("type"),
                            level = SafetyLevel.valueOf(obj.getString("level")),
                            title = obj.getString("title"),
                            detail = obj.getString("detail"),
                            peakValue = obj.getString("peak")
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun saveAlertLog(events: List<AlertEvent>) {
        val arr = JSONArray()
        events.take(40).forEach { ev ->
            arr.put(
                JSONObject()
                    .put("id", ev.id)
                    .put("ts", ev.timestampMs)
                    .put("type", ev.metricType)
                    .put("level", ev.level.name)
                    .put("title", ev.title)
                    .put("detail", ev.detail)
                    .put("peak", ev.peakValue)
            )
        }
        prefs.edit().putString(KEY_ALERT_LOG, arr.toString()).apply()
    }

    fun clearPairing() {
        prefs.edit()
            .putBoolean(KEY_PAIRED, false)
            .remove(KEY_BLE_ADDR)
            .remove(KEY_HOST)
            .apply()
    }

    companion object {
        private const val KEY_PAIRED = "is_paired"
        private const val KEY_BLE_ADDR = "ble_address"
        private const val KEY_HOST = "unoq_host"
        private const val KEY_PORT = "unoq_port"
        private const val KEY_DEV_NAME = "dev_name"
        private const val KEY_AIR_WARN = "air_warn"
        private const val KEY_AIR_DANGER = "air_danger"
        private const val KEY_NOISE_WARN = "noise_warn"
        private const val KEY_NOISE_DANGER = "noise_danger"
        private const val KEY_DIVIDER = "use_divider"
        private const val KEY_MIC_OFFSET = "mic_offset"
        private const val KEY_BUZZER_ENABLED = "buzzer_enabled"
        private const val KEY_BUZZER_WARN = "buzzer_warn"
        private const val KEY_BUZZER_DANGER = "buzzer_danger"
        private const val KEY_NOTIF_ENABLED = "notif_enabled"
        private const val KEY_VIB_ENABLED = "vib_enabled"
        private const val KEY_VIB_PATTERN = "vib_pattern"
        private const val KEY_ALERT_WARN = "alert_warn"
        private const val KEY_ALERT_DANGER = "alert_danger"
        private const val KEY_BG_MONITOR = "bg_monitor_live_capsule"
        private const val KEY_ALERT_LOG = "alert_log"
    }
}
