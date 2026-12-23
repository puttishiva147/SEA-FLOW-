package com.seaflow.shared.audio

/**
 * Adaptive noise-floor Voice Activity Detector (VAD) with hangover frames.
 * Tracks ambient energy separately instead of blindly increasing microphone gain,
 * reducing false triggers from steady fan/room noise.
 */
class VadDetector(
    private val minSpeechRms: Float = 0.015f,
    private val speechOverNoiseRatio: Float = 2.6f,
    private val hangoverFrames: Int = 10,
    private val noiseFloorAlpha: Float = 0.06f,
    private val maxNoiseFloorRms: Float = 0.12f
) {
    private var noiseFloor = 0.005f
    private var remainingHangover = 0
    private var inSpeech = false

    fun currentNoiseFloor(): Float = noiseFloor

    fun isSpeechActive(): Boolean = inSpeech

    fun reset() {
        noiseFloor = 0.005f
        remainingHangover = 0
        inSpeech = false
    }

    /** Returns true while voice activity (or trailing hangover) is detected. */
    fun process(frame: ProsodyFrame): Boolean {
        val threshold = maxOf(minSpeechRms, noiseFloor * speechOverNoiseRatio)
        val spectralLikelyVoice = frame.zeroCrossingRate in 0.01f..0.45f
        val energyAboveThreshold = frame.rms >= threshold && (frame.voiced || spectralLikelyVoice)

        if (energyAboveThreshold) {
            inSpeech = true
            remainingHangover = hangoverFrames
        } else {
            // Slowly adapt noise floor downward fast / upward gradually only on non-speech frames.
            val target = frame.rms.coerceIn(0.002f, maxNoiseFloorRms)
            val alpha = if (target < noiseFloor) noiseFloorAlpha * 2.5f else noiseFloorAlpha
            noiseFloor = (noiseFloor * (1f - alpha) + target * alpha).coerceIn(0.002f, maxNoiseFloorRms)

            if (remainingHangover > 0) {
                remainingHangover--
                inSpeech = true
            } else {
                inSpeech = false
            }
        }
        return inSpeech
    }
}
