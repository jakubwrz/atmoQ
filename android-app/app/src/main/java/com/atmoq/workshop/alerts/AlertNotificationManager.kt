package com.atmoq.workshop.alerts

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.atmoq.workshop.MainActivity
import com.atmoq.workshop.R
import com.atmoq.workshop.model.SafetyLevel
import com.atmoq.workshop.model.TelemetrySample
import kotlin.math.roundToInt

class AlertNotificationManager(private val context: Context) {

    private val manager = context.getSystemService(NotificationManager::class.java)

    init {
        ensureChannels()
    }

    fun ensureChannels() {
        // Remove legacy IMPORTANCE_LOW channel so upgrades get the promotable Magic Capsule channel
        runCatching { manager?.deleteNotificationChannel(LEGACY_CHANNEL_MONITOR) }

        val liveCapsuleChannel = NotificationChannel(
            CHANNEL_LIVE_CAPSULE,
            "Magic Capsule & Live Updates",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "Live workshop air and noise pill in Honor Magic Capsule, status bar, and lock screen"
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }

        val hazardChannel = NotificationChannel(
            CHANNEL_HAZARD,
            "Workshop Air & Noise Warnings",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Urgent alerts when workshop air pollution or noise exceeds healthy norms"
            enableVibration(true)
            enableLights(true)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }

        manager?.createNotificationChannel(liveCapsuleChannel)
        manager?.createNotificationChannel(hazardChannel)
    }

    fun hasNotificationPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun isLiveUpdatesApiSupported(): Boolean = Build.VERSION.SDK_INT >= API_ANDROID_16

    /**
     * Checks NotificationManager.canPostPromotedNotifications() on Android 16/17+ via reflection
     * so the app compiles cleanly against SDK 35 while supporting Android 16 & 17 devices.
     */
    fun canPostPromotedLiveUpdates(): Boolean {
        if (!hasNotificationPermission()) return false
        if (Build.VERSION.SDK_INT < API_ANDROID_16) return true
        val nm = manager ?: return false
        return runCatching {
            val method = NotificationManager::class.java.getMethod("canPostPromotedNotifications")
            (method.invoke(nm) as? Boolean) ?: true
        }.getOrDefault(true)
    }

    fun buildManageLiveUpdatesIntent(): Intent {
        if (Build.VERSION.SDK_INT >= API_ANDROID_16) {
            val promoteIntent = Intent(ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            }
            if (promoteIntent.resolveActivity(context.packageManager) != null) {
                return promoteIntent
            }
        }
        return Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        }
    }

    /**
     * Builds an Android 16/17 Promoted Ongoing Notification ("Live Update") compatible with
     * Honor Magic Capsule (MagicOS) and status-bar live chips.
     *
     * Strictly satisfies Notification.hasPromotableCharacteristics():
     * - setOngoing(true)
     * - non-empty contentTitle
     * - EXTRA_REQUEST_PROMOTED_ONGOING = true & EXTRA_SHORT_CRITICAL_TEXT <= 7 chars
     * - BigTextStyle (no custom RemoteViews)
     * - NOT group summary and NOT colorized (setColorized is intentionally omitted)
     */
    fun buildMonitorNotification(sample: TelemetrySample, deviceName: String): Notification {
        val openIntent = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val stopIntent = PendingIntent.getService(
            context,
            1,
            Intent(context, AtmoQMonitorService::class.java).setAction(AtmoQMonitorService.ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val snoozeIntent = PendingIntent.getService(
            context,
            2,
            Intent(context, AtmoQMonitorService::class.java).setAction(AtmoQMonitorService.ACTION_SNOOZE_BUZZER),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val cleanName = deviceName.trim().ifEmpty { "AtmoQ" }
        val chipText = formatCapsuleChipText(sample)
        val hasReadings = sample.airQualityIndex > 0 || sample.noiseDb > 0.1f

        val title = if (hasReadings) {
            "$cleanName · ${sample.overallLevel.label}"
        } else {
            "$cleanName · Monitoring"
        }

        val compactSummary = if (hasReadings) {
            "Air ${sample.airQualityIndex} AQI · Noise ${sample.noiseDb.roundToInt()} dB"
        } else if (sample.warmingUp) {
            "Sensor warming up (${sample.warmupSecRemaining}s remaining)"
        } else {
            "Connected · Waiting for live workshop readings"
        }

        val expandedSummary = if (hasReadings) {
            buildString {
                append("Air ${sample.airQualityIndex} AQI (${sample.airLevel.label})")
                append(" · Noise ${"%.1f".format(sample.noiseDb)} dB (${sample.noiseLevel.label})")
                if (sample.vocPpm > 0f) {
                    append("\nVOC ${"%.2f".format(sample.vocPpm)} ppm")
                }
                if (sample.overallLevel.severityRank >= SafetyLevel.WARNING.severityRank) {
                    append(" — exceeds healthy workshop norms")
                }
            }
        } else {
            compactSummary
        }

        val promotedExtras = Bundle().apply {
            putBoolean(EXTRA_REQUEST_PROMOTED_ONGOING, true)
            putString(EXTRA_SHORT_CRITICAL_TEXT, chipText)
        }

        val builder = NotificationCompat.Builder(context, CHANNEL_LIVE_CAPSULE)
            .setSmallIcon(R.drawable.ic_stat_atmoq)
            .setContentTitle(title)
            .setContentText(compactSummary)
            .setSubText(sample.overallLevel.label)
            .setStyle(NotificationCompat.BigTextStyle().bigText(expandedSummary))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(true)
            .setWhen(sample.timestampMs.takeIf { it > 0L } ?: System.currentTimeMillis())
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setColor(accentColorForLevel(sample.overallLevel))
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openIntent)
            .addExtras(promotedExtras)

        if (sample.overallLevel.severityRank >= SafetyLevel.WARNING.severityRank || sample.buzzerActive) {
            builder.addAction(0, "Snooze Buzzer 5m", snoozeIntent)
        }
        builder.addAction(0, "Stop Live", stopIntent)

        return builder.build().also { notification ->
            notification.extras.putBoolean(EXTRA_REQUEST_PROMOTED_ONGOING, true)
            notification.extras.putString(EXTRA_SHORT_CRITICAL_TEXT, chipText)
        }
    }

    fun showHazardNotification(
        title: String,
        detail: String,
        level: SafetyLevel
    ) {
        if (!hasNotificationPermission()) return

        val openIntent = PendingIntent.getActivity(
            context,
            10,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val snoozeIntent = PendingIntent.getService(
            context,
            11,
            Intent(context, AtmoQMonitorService::class.java).setAction(AtmoQMonitorService.ACTION_SNOOZE_BUZZER),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val ackIntent = PendingIntent.getService(
            context,
            12,
            Intent(context, AtmoQMonitorService::class.java).setAction(AtmoQMonitorService.ACTION_ACKNOWLEDGE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notif = NotificationCompat.Builder(context, CHANNEL_HAZARD)
            .setSmallIcon(R.drawable.ic_stat_atmoq)
            .setContentTitle(title)
            .setContentText(detail)
            .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
            .setPriority(
                if (level == SafetyLevel.DANGER) NotificationCompat.PRIORITY_MAX
                else NotificationCompat.PRIORITY_HIGH
            )
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setColor(accentColorForLevel(level))
            .setAutoCancel(true)
            .setContentIntent(openIntent)
            .addAction(0, "Snooze Buzzer 5m", snoozeIntent)
            .addAction(0, "Acknowledge", ackIntent)
            .build()

        manager?.notify(NOTIF_ID_HAZARD, notif)
    }

    fun updateMonitorNotification(sample: TelemetrySample, deviceName: String) {
        if (!hasNotificationPermission()) return
        manager?.notify(NOTIF_ID_MONITOR, buildMonitorNotification(sample, deviceName))
    }

    fun clearHazardNotification() {
        manager?.cancel(NOTIF_ID_HAZARD)
    }

    companion object {
        private const val LEGACY_CHANNEL_MONITOR = "atmoq_monitor"
        const val CHANNEL_LIVE_CAPSULE = "atmoq_live_capsule"
        const val CHANNEL_HAZARD = "atmoq_hazard"
        const val NOTIF_ID_MONITOR = 1001
        const val NOTIF_ID_HAZARD = 1002

        private const val API_ANDROID_16 = 36
        const val EXTRA_REQUEST_PROMOTED_ONGOING = "android.requestPromotedOngoing"
        const val EXTRA_SHORT_CRITICAL_TEXT = "android.shortCriticalText"
        private const val ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS =
            "android.settings.APP_NOTIFICATION_PROMOTION_SETTINGS"

        /**
         * Concise status-bar / Magic Capsule chip text (<= 7 chars so Android 16/17 & MagicOS
         * never truncate the live metric pill).
         */
        fun formatCapsuleChipText(sample: TelemetrySample): String {
            val hasReadings = sample.airQualityIndex > 0 || sample.noiseDb > 0.1f
            if (!hasReadings) {
                return if (sample.warmingUp) "Warmup" else "Live"
            }
            val clampedAqi = sample.airQualityIndex.coerceIn(0, 999)
            val clampedDb = sample.noiseDb.roundToInt().coerceIn(0, 199)
            return when {
                sample.airLevel.severityRank >= SafetyLevel.WARNING.severityRank -> "$clampedAqi AQI"
                sample.noiseLevel.severityRank >= SafetyLevel.WARNING.severityRank -> "$clampedDb dB"
                sample.noiseLevel.severityRank > sample.airLevel.severityRank -> "$clampedDb dB"
                else -> "$clampedAqi AQI"
            }
        }

        private fun accentColorForLevel(level: SafetyLevel): Int = when (level) {
            SafetyLevel.OPTIMAL -> 0xFF1F9D55.toInt()
            SafetyLevel.MODERATE -> 0xFF2563EB.toInt()
            SafetyLevel.WARNING -> 0xFFD97706.toInt()
            SafetyLevel.DANGER -> 0xFFDC2626.toInt()
        }
    }
}
