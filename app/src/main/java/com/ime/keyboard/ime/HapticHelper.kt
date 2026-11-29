package com.ime.keyboard.ime

import android.content.Context
import android.media.AudioAttributes
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings

/**
 * Shared haptic feedback helper supporting adjustable vibration strength (10..100%)
 * while strictly respecting system HAPTIC_FEEDBACK_ENABLED and proper touch attributes.
 */
object HapticHelper {

    @Suppress("DEPRECATION")
    fun vibrateKey(context: Context, strengthPercent: Int) {
        // Strictly respect system-wide Haptic Feedback setting
        val systemHapticOn = runCatching {
            Settings.System.getInt(
                context.contentResolver,
                Settings.System.HAPTIC_FEEDBACK_ENABLED,
                1
            ) != 0
        }.getOrDefault(true)
        if (!systemHapticOn) return

        val pct = strengthPercent.coerceIn(10, 100)
        val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            vm?.defaultVibrator
        } else {
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
        if (vibrator == null || !vibrator.hasVibrator()) return

        val durationMs = (8L + (pct * 22L) / 100L).coerceIn(8L, 30L)
        val amplitude = if (vibrator.hasAmplitudeControl()) {
            (35 + (pct * 220) / 100).coerceIn(35, 255)
        } else {
            VibrationEffect.DEFAULT_AMPLITUDE
        }
        val effect = VibrationEffect.createOneShot(durationMs, amplitude)

        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val attrs = VibrationAttributes.Builder()
                    .setUsage(VibrationAttributes.USAGE_TOUCH)
                    .build()
                vibrator.vibrate(effect, attrs)
            } else {
                val audioAttrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                vibrator.vibrate(effect, audioAttrs)
            }
        }
    }
}
