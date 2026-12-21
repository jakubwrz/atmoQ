package com.atmoq.workshop.alerts

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import com.atmoq.workshop.AtmoQApplication
import com.atmoq.workshop.model.SafetyLevel
import com.atmoq.workshop.model.TelemetrySample
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class AtmoQMonitorService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onCreate() {
        super.onCreate()
        val app = application as AtmoQApplication
        val initial = app.repository.uiState.value
        promoteForeground(app, initial.telemetry, initial.deviceConfig.deviceName)

        serviceScope.launch {
            var lastNotifMs = 0L
            var lastLevel: SafetyLevel? = null
            var lastChipText = ""

            app.repository.uiState.collectLatest { state ->
                val sample = state.telemetry
                val chipText = AlertNotificationManager.formatCapsuleChipText(sample)
                val now = System.currentTimeMillis()

                val levelChanged = sample.overallLevel != lastLevel
                val firstRealReading = lastChipText == "Live" && chipText != "Live"
                val chipChangedAfterShortInterval =
                    chipText != lastChipText && (now - lastNotifMs >= 1500L)
                val periodicRefresh = (now - lastNotifMs >= 3000L)

                if (levelChanged || firstRealReading || chipChangedAfterShortInterval || periodicRefresh) {
                    lastNotifMs = now
                    lastLevel = sample.overallLevel
                    lastChipText = chipText
                    app.notificationManager.updateMonitorNotification(
                        sample,
                        state.deviceConfig.deviceName
                    )
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as AtmoQApplication
        when (intent?.action) {
            ACTION_STOP -> {
                app.repository.setBackgroundMonitoring(false)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_SNOOZE_BUZZER -> {
                val cur = app.repository.uiState.value
                promoteForeground(app, cur.telemetry, cur.deviceConfig.deviceName)
                app.repository.snoozeBuzzer(5)
                app.notificationManager.clearHazardNotification()
            }
            ACTION_ACKNOWLEDGE -> {
                val cur = app.repository.uiState.value
                promoteForeground(app, cur.telemetry, cur.deviceConfig.deviceName)
                app.repository.acknowledgeActiveHazard()
                app.notificationManager.clearHazardNotification()
            }
            else -> {
                val cur = app.repository.uiState.value
                promoteForeground(app, cur.telemetry, cur.deviceConfig.deviceName)
            }
        }
        return START_STICKY
    }

    private fun promoteForeground(
        app: AtmoQApplication,
        sample: TelemetrySample,
        deviceName: String
    ) {
        val notification = app.notificationManager.buildMonitorNotification(sample, deviceName)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                AlertNotificationManager.NOTIF_ID_MONITOR,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(AlertNotificationManager.NOTIF_ID_MONITOR, notification)
        }
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_START = "com.atmoq.workshop.action.START_MONITOR"
        const val ACTION_STOP = "com.atmoq.workshop.action.STOP_MONITOR"
        const val ACTION_SNOOZE_BUZZER = "com.atmoq.workshop.action.SNOOZE_BUZZER"
        const val ACTION_ACKNOWLEDGE = "com.atmoq.workshop.action.ACKNOWLEDGE"

        fun start(context: Context) {
            val intent = Intent(context, AtmoQMonitorService::class.java).setAction(ACTION_START)
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, AtmoQMonitorService::class.java).setAction(ACTION_STOP)
            context.stopService(intent)
        }
    }
}
