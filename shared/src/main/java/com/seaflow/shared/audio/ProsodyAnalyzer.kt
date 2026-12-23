package com.seaflow.shared.audio

import kotlin.math.sqrt

/**
 * Acoustic feature extractor for mono PCM16 audio frames.
 * Estimates vocal delivery signals (RMS, ZCR, autocorrelation pitch) only;
 * does not claim to detect human emotion.
 */
data class ProsodyFrame(
    val rms: Float,
    val zeroCrossingRate: Float,
    val pitchHz: Float?,
    val voiced: Boolean,
    val normalizedLevel: Float = (rms * 5.0f).coerceIn(0f, 1f)
)

object ProsodyAnalyzer {
    fun analyzePcm16(samples: ShortArray, sampleRateHz: Int = 16_000): ProsodyFrame {
        require(sampleRateHz in 8_000..48_000) { "Unsupported sample rate: $sampleRateHz" }
        if (samples.size < sampleRateHz / 100) {
            return ProsodyFrame(0f, 0f, null, false, 0f)
        }

        var energy = 0.0
        var crossings = 0
        var sum = 0.0
        for (i in samples.indices) {
            val s = samples[i].toDouble()
            sum += s
            val value = s / 32768.0
            energy += value * value
            if (i > 0 && ((samples[i - 1] < 0 && samples[i] >= 0) ||
                    (samples[i - 1] >= 0 && samples[i] < 0))
            ) {
                crossings++
            }
        }
        val rms = sqrt(energy / samples.size).toFloat()
        val zcr = crossings.toFloat() / (samples.size - 1).coerceAtLeast(1)
        val level = (rms * 5.0f).coerceIn(0f, 1f)
        if (rms < 0.008f) {
            return ProsodyFrame(rms, zcr, null, false, level)
        }

        // Autocorrelation pitch estimate constrained to 70–350 Hz for adult speech.
        val minLag = (sampleRateHz / 350).coerceAtLeast(1)
        val maxLag = (sampleRateHz / 70).coerceAtMost(samples.size / 2)
        val mean = sum / samples.size
        var bestLag = -1
        var bestCorrelation = 0.0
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
        val pitch = if (bestLag > 0 && bestCorrelation >= 0.55) {
            sampleRateHz.toFloat() / bestLag
        } else {
            null
        }
        return ProsodyFrame(rms, zcr, pitch, pitch != null, level)
    }

    /** Computes normalized RMS amplitude [0..1] from raw little-endian PCM16 bytes. */
    fun pcm16LeAmplitude(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset): Float {
        if (length < 2) return 0f
        var energy = 0.0
        var count = 0
        var i = offset
        val end = (offset + length - 1).coerceAtMost(bytes.size - 1)
        while (i < end) {
            val lo = bytes[i].toInt() and 0xFF
            val hi = bytes[i + 1].toInt()
            val sample = ((hi shl 8) or lo).toShort().toDouble() / 32768.0
            energy += sample * sample
            count++
            i += 2
        }
        if (count == 0) return 0f
        return (sqrt(energy / count).toFloat() * 4.2f).coerceIn(0f, 1f)
    }
}
