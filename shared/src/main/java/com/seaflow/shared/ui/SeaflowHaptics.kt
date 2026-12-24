package com.seaflow.shared.ui

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/**
 * Tactile haptic feedback engine for SEA FLOW.
 * Gracefully becomes a no-op on TV boxes / devices without a vibrator motor.
 */
class SeaflowHaptics(context: Context) {
    private val vibrator: Vibrator? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }.getOrNull()?.takeIf { runCatching { it.hasVibrator() }.getOrDefault(false) }

    fun tick() = predefinedOrMs(VibrationEffect.EFFECT_TICK, 16L, 110)

    fun tap() = predefinedOrMs(VibrationEffect.EFFECT_CLICK, 24L, 160)

    fun dpad() = predefinedOrMs(VibrationEffect.EFFECT_TICK, 20L, 145)

    fun heavy() = predefinedOrMs(VibrationEffect.EFFECT_HEAVY_CLICK, 40L, 220)

    fun wake() = waveform(longArrayOf(0, 22, 45, 38), intArrayOf(0, 140, 0, 220))

    fun listeningStart() = waveform(longArrayOf(0, 28, 35, 18), intArrayOf(0, 180, 0, 120))

    fun success() = waveform(longArrayOf(0, 20, 40, 32), intArrayOf(0, 150, 0, 230))

    fun paired() = waveform(longArrayOf(0, 25, 45, 25, 45, 55), intArrayOf(0, 150, 0, 190, 0, 255))

    fun error() = waveform(longArrayOf(0, 55, 55, 55), intArrayOf(0, 220, 0, 220))

    private fun predefinedOrMs(effectId: Int, fallbackMs: Long, amplitude: Int) {
        val v = vibrator ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                v.vibrate(VibrationEffect.createPredefined(effectId))
            } else {
                v.vibrate(VibrationEffect.createOneShot(fallbackMs, amplitude))
            }
        }
    }

    private fun waveform(timings: LongArray, amplitudes: IntArray) {
        val v = vibrator ?: return
        runCatching {
            if (v.hasAmplitudeControl()) {
                v.vibrate(VibrationEffect.createWaveform(timings, amplitudes, -1))
            } else {
                v.vibrate(VibrationEffect.createWaveform(timings, -1))
            }
        }
    }
}

@Composable
fun rememberSeaflowHaptics(): SeaflowHaptics {
    val context = LocalContext.current.applicationContext
    return remember(context) { SeaflowHaptics(context) }
}
