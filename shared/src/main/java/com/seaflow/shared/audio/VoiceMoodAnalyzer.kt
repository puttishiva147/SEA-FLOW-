package com.seaflow.shared.audio

import com.seaflow.shared.protocol.SeaflowMood
import kotlin.math.max

data class MoodReading(
    val mood: SeaflowMood,
    val label: String,
    val confidence: Float
)

/**
 * Lightweight, on-device heuristic using RMS energy, utterance timing, and text cues.
 * Estimates vocal delivery cautiously; defaults to NEUTRAL when uncertain and never
 * asserts a person's true emotion as fact.
 */
object VoiceMoodAnalyzer {
    fun classify(text: String, durationMs: Long, meanRmsDb: Float, peakRmsDb: Float): MoodReading {
        val words = text.trim().split(Regex("\\s+")).filter { it.isNotBlank() }.size
        val wordsPerSecond = words / (max(400L, durationMs).toFloat() / 1000f)
        val normalized = text.lowercase()
        val question = normalized.contains("?") ||
            normalized.startsWith("why ") ||
            normalized.startsWith("how ") ||
            normalized.startsWith("what ") ||
            normalized.startsWith("when ") ||
            normalized.startsWith("where ") ||
            normalized.startsWith("can ") ||
            normalized.startsWith("could ")

        val result = when {
            meanRmsDb > 8.5f && wordsPerSecond > 2.8f ->
                MoodReading(SeaflowMood.FRUSTRATED, "Keeping things calm and concise.", 0.56f)
            meanRmsDb > 7.5f && wordsPerSecond > 2.2f ->
                MoodReading(SeaflowMood.ENERGETIC, "Ready when you are!", 0.54f)
            normalized.contains("thank") || normalized.contains("great") ||
                normalized.contains("awesome") || normalized.contains("happy") ||
                normalized.contains("nice") ->
                MoodReading(SeaflowMood.HAPPY, "Glad to help.", 0.48f)
            normalized.contains("sorry") || normalized.contains("problem") ||
                normalized.contains("not working") || normalized.contains("error") ->
                MoodReading(SeaflowMood.CONCERNED, "Let's sort this out.", 0.46f)
            meanRmsDb < 2.0f && wordsPerSecond < 1.7f ->
                MoodReading(SeaflowMood.GENTLE, "I'm here. Take your time.", 0.48f)
            question ->
                MoodReading(SeaflowMood.CURIOUS, "Let me check that.", 0.50f)
            meanRmsDb < 3.0f && wordsPerSecond < 1.4f ->
                MoodReading(SeaflowMood.SLEEPY, "Standing by softly.", 0.40f)
            else ->
                MoodReading(SeaflowMood.NEUTRAL, "Listening clearly.", 0.60f)
        }

        // Guard against a single loud transient spike distorting the estimate.
        return if (peakRmsDb - meanRmsDb > 12f && result.mood == SeaflowMood.FRUSTRATED) {
            MoodReading(SeaflowMood.NEUTRAL, "Listening clearly.", 0.35f)
        } else {
            result
        }
    }
}
