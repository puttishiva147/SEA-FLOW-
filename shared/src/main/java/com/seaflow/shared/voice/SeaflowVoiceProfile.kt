package com.seaflow.shared.voice

import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import com.seaflow.shared.protocol.SeaflowMood
import java.util.Locale

/**
 * Official SEA FLOW voice identity:
 *   Male · Deep · Confident · Professional · Indian English (en-IN)
 *
 * Android's installed TTS engine determines the actual available voices and timbre.
 * When connected to SEA FLOW TV Companion, the Phone synthesizes the reply once and
 * streams the PCM audio to the TV so both devices share the exact same voice.
 */
object SeaflowVoiceProfile {
    val PREFERRED_LOCALE: Locale = Locale("en", "IN")
    const val DEFAULT_PITCH = 0.80f
    const val DEFAULT_SPEECH_RATE = 0.92f
    const val GENTLE_PITCH = 0.76f
    const val GENTLE_SPEECH_RATE = 0.87f
    const val ENERGETIC_PITCH = 0.83f
    const val ENERGETIC_SPEECH_RATE = 0.96f

    data class VoiceSpec(
        val name: String,
        val languageTag: String,
        val quality: Int,
        val networkRequired: Boolean
    )

    data class DeliveryParams(val pitch: Float, val speechRate: Float)

    fun deliveryForMood(mood: SeaflowMood): DeliveryParams = when (mood) {
        SeaflowMood.FRUSTRATED, SeaflowMood.GENTLE, SeaflowMood.CONCERNED, SeaflowMood.SLEEPY ->
            DeliveryParams(GENTLE_PITCH, GENTLE_SPEECH_RATE)
        SeaflowMood.ENERGETIC, SeaflowMood.HAPPY ->
            DeliveryParams(ENERGETIC_PITCH, ENERGETIC_SPEECH_RATE)
        SeaflowMood.CURIOUS, SeaflowMood.NEUTRAL ->
            DeliveryParams(DEFAULT_PITCH, DEFAULT_SPEECH_RATE)
    }

    /**
     * Scores an installed TTS voice candidate for SEA FLOW's male Indian English profile.
     * Higher is better; negative means poor match. Pure function for deterministic unit testing.
     */
    fun scoreVoiceCandidate(spec: VoiceSpec): Int {
        val name = spec.name.lowercase(Locale.ROOT)
        val lang = spec.languageTag.lowercase(Locale.ROOT)
        var score = 0

        // Locale priority: exact en-IN first, then English variants.
        when {
            lang.startsWith("en-in") || lang.startsWith("en_in") -> score += 100
            lang.startsWith("en") -> score += 30
            else -> score -= 100
        }

        // Heuristic male preference based on common Android/Google/Samsung TTS voice names.
        val maleHints = listOf(
            "male", "-enc-", "-end-", "-enm-", "ene", "rishi", "prabhat", "neeraj",
            "arjun", "kabir", "dev", "iom", "iob", "ind-e", "in-x-ene", "in-x-end", "in-x-enc"
        )
        val femaleHints = listOf(
            "female", "veena", "lekha", "aditi", "raveena", "priya", "ananya", "kajal",
            "in-x-ena", "in-x-enb", "in-x-enf", "in-x-eng", "-ena-", "-enb-", "-enf-"
        )
        if (maleHints.any { name.contains(it) }) score += 45
        if (femaleHints.any { name.contains(it) }) score -= 45

        // Prefer high-quality local voices when available to minimize latency and keep offline parity.
        score += (spec.quality / 50).coerceIn(0, 12)
        if (!spec.networkRequired) score += 10

        return score
    }

    fun selectBestVoice(candidates: Collection<Voice>): Voice? =
        candidates.maxByOrNull { voice ->
            scoreVoiceCandidate(
                VoiceSpec(
                    name = voice.name,
                    languageTag = voice.locale?.toLanguageTag().orEmpty(),
                    quality = voice.quality,
                    networkRequired = voice.isNetworkConnectionRequired
                )
            )
        }?.takeIf { voice ->
            scoreVoiceCandidate(
                VoiceSpec(
                    name = voice.name,
                    languageTag = voice.locale?.toLanguageTag().orEmpty(),
                    quality = voice.quality,
                    networkRequired = voice.isNetworkConnectionRequired
                )
            ) > 0
        }

    /** Configures an initialized Android TextToSpeech instance with SEA FLOW's voice identity. */
    fun applyTo(engine: TextToSpeech, mood: SeaflowMood = SeaflowMood.NEUTRAL): String {
        val langResult = engine.setLanguage(PREFERRED_LOCALE)
        if (langResult == TextToSpeech.LANG_MISSING_DATA || langResult == TextToSpeech.LANG_NOT_SUPPORTED) {
            engine.language = Locale.ENGLISH
        }
        val selectedVoice = runCatching {
            engine.voices?.let(::selectBestVoice)
        }.getOrNull()
        if (selectedVoice != null) {
            runCatching { engine.voice = selectedVoice }
        }
        val delivery = deliveryForMood(mood)
        engine.setPitch(delivery.pitch)
        engine.setSpeechRate(delivery.speechRate)
        return selectedVoice?.let { "${it.name} (${it.locale.toLanguageTag()})" }
            ?: "Default ${engine.language?.toLanguageTag() ?: "en"}"
    }
}
