package com.seaflow.remote

import kotlin.math.max

/**
 * Lightweight, on-device heuristic using SpeechRecognizer's RMS callbacks and
 * utterance timing. This estimates vocal delivery, not a person's true feelings.
 */
internal enum class SeaflowMood {
    NEUTRAL, ENERGETIC, FRUSTRATED, GENTLE, CURIOUS, SLEEPY
}

internal data class MoodReading(
    val mood: SeaflowMood,
    val label: String,
    val confidence: Float
)

internal object VoiceMoodAnalyzer {
    fun classify(text: String, durationMs: Long, meanRmsDb: Float, peakRmsDb: Float): MoodReading {
        val words = text.trim().split(Regex("\\s+")).filter { it.isNotBlank() }.size
        val wordsPerSecond = words / (max(400L, durationMs).toFloat() / 1000f)
        val normalized = text.lowercase()
        val question = normalized.contains("?") || normalized.startsWith("why ") ||
            normalized.startsWith("how ") || normalized.startsWith("what ") ||
            normalized.startsWith("can ") || normalized.startsWith("could ")

        val result = when {
            meanRmsDb > 8.5f && wordsPerSecond > 2.8f ->
                MoodReading(SeaflowMood.FRUSTRATED, "You sound quite intense. I'll keep things calm.", 0.58f)
            meanRmsDb > 7.5f && wordsPerSecond > 2.2f ->
                MoodReading(SeaflowMood.ENERGETIC, "You sound energetic. Let's go!", 0.55f)
            meanRmsDb < 2.0f && wordsPerSecond < 1.7f ->
                MoodReading(SeaflowMood.GENTLE, "I'm here. Take your time.", 0.48f)
            normalized.contains("thank") || normalized.contains("great") ||
                normalized.contains("awesome") || normalized.contains("happy") ->
                MoodReading(SeaflowMood.ENERGETIC, "Glad to hear that.", 0.42f)
            question -> MoodReading(SeaflowMood.CURIOUS, "Let's figure that out.", 0.50f)
            meanRmsDb < 3.0f && wordsPerSecond < 1.4f ->
                MoodReading(SeaflowMood.SLEEPY, "I'm listening. No rush.", 0.40f)
            else -> MoodReading(SeaflowMood.NEUTRAL, "I'm listening.", 0.60f)
        }
        // Peak is retained as a guard against a single loud transient dominating the estimate.
        return if (peakRmsDb - meanRmsDb > 12f && result.mood == SeaflowMood.FRUSTRATED)
            MoodReading(SeaflowMood.NEUTRAL, "I'm listening.", 0.35f) else result
    }
}
