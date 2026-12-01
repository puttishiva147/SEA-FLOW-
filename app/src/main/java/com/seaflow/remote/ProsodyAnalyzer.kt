package com.seaflow.remote

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * Acoustic feature extractor for mono PCM16 audio.
 * It estimates vocal delivery features only; it does not classify emotion.
 * Feed short voiced frames (typically 20–40 ms) from an explicitly permitted mic.
 */
internal data class ProsodyFrame(
    val rms: Float,
    val zeroCrossingRate: Float,
    val pitchHz: Float?,
    val voiced: Boolean
)

internal object ProsodyAnalyzer {
    fun analyzePcm16(samples: ShortArray, sampleRateHz: Int = 16_000): ProsodyFrame {
        require(sampleRateHz in 8_000..48_000) { "Unsupported sample rate." }
        if (samples.size < sampleRateHz / 100) {
            return ProsodyFrame(0f, 0f, null, false)
        }

        var energy = 0.0
        var crossings = 0
        for (i in samples.indices) {
            val value = samples[i].toDouble() / 32768.0
            energy += value * value
            if (i > 0 && ((samples[i - 1] < 0 && samples[i] >= 0) ||
                        (samples[i - 1] >= 0 && samples[i] < 0))) crossings++
        }
        val rms = sqrt(energy / samples.size).toFloat()
        val zcr = crossings.toFloat() / (samples.size - 1).coerceAtLeast(1)
        if (rms < 0.008f) return ProsodyFrame(rms, zcr, null, false)

        // Autocorrelation pitch estimate. Limit search to 70–350 Hz to reduce
        // octave errors for ordinary adult speech; this is not a voice identity model.
        val minLag = (sampleRateHz / 350).coerceAtLeast(1)
        val maxLag = (sampleRateHz / 70).coerceAtMost(samples.size / 2)
        var bestLag = -1
        var bestCorrelation = 0.0
        val mean = samples.map { it.toDouble() }.average()
        for (lag in minLag..maxLag) {
            var cross = 0.0
            var leftEnergy = 0.0
            var rightEnergy = 0.0
            for (i in 0 until samples.size - lag) {
                val a = samples[i].toDouble() - mean
                val b = samples[i + lag].toDouble() - mean
                cross += a * b
                leftEnergy += a * a
                rightEnergy += b * b
            }
            val denominator = sqrt(leftEnergy * rightEnergy)
            val correlation = if (denominator > 0.0) cross / denominator else 0.0
            if (correlation > bestCorrelation) {
                bestCorrelation = correlation
                bestLag = lag
            }
        }
        val pitch = if (bestLag > 0 && bestCorrelation >= 0.55)
            sampleRateHz.toFloat() / bestLag else null
        return ProsodyFrame(rms, zcr, pitch, pitch != null)
    }
}
