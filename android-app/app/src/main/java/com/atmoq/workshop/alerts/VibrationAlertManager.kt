package com.atmoq.workshop.alerts

import android.content.Context
import android.media.AudioAttributes
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.atmoq.workshop.model.SafetyLevel
import com.atmoq.workshop.model.VibrationPattern

class VibrationAlertManager(private val context: Context) {

    private val vibrator: Vibrator? by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val manager = context.getSystemService(VibratorManager::class.java)
            manager?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }

    fun vibrateForAlert(level: SafetyLevel, pattern: VibrationPattern) {
        val vib = vibrator ?: return
        if (!vib.hasVibrator()) return

        val effect = when (pattern) {
            VibrationPattern.PULSE -> {
                if (level == SafetyLevel.DANGER) {
                    VibrationEffect.createWaveform(
                        longArrayOf(0, 220, 110, 220, 110, 340),
                        intArrayOf(0, 255, 0, 255, 0, 255),
                        -1
                    )
                } else {
                    VibrationEffect.createWaveform(
                        longArrayOf(0, 140, 110, 140),
                        intArrayOf(0, 200, 0, 200),
                        -1
                    )
                }
            }

            VibrationPattern.URGENT_SOS -> {
                VibrationEffect.createWaveform(
                    longArrayOf(0, 120, 80, 120, 80, 120, 160, 320, 100, 320, 100, 320),
                    intArrayOf(0, 255, 0, 255, 0, 255, 0, 255, 0, 255, 0, 255),
                    -1
                )
            }

            VibrationPattern.CONTINUOUS -> {
                val duration = if (level == SafetyLevel.DANGER) 850L else 450L
                VibrationEffect.createOneShot(duration, VibrationEffect.DEFAULT_AMPLITUDE)
            }
        }

        vibrateWithAlarmUsage(vib, effect)
    }

    fun testPattern(pattern: VibrationPattern) {
        vibrateForAlert(SafetyLevel.DANGER, pattern)
    }

    fun hapticTick() {
        val vib = vibrator ?: return
        if (!vib.hasVibrator()) return
        runCatching {
            vib.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK))
        }
    }

    fun cancel() {
        runCatching { vibrator?.cancel() }
    }

    private fun vibrateWithAlarmUsage(vib: Vibrator, effect: VibrationEffect) {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val attrs = VibrationAttributes.Builder()
                    .setUsage(VibrationAttributes.USAGE_ALARM)
                    .build()
                vib.vibrate(effect, attrs)
            } else {
                @Suppress("DEPRECATION")
                val audioAttrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                @Suppress("DEPRECATION")
                vib.vibrate(effect, audioAttrs)
            }
        }
    }
}
