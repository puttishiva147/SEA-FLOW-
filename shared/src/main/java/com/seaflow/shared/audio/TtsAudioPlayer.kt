package com.seaflow.shared.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack

/**
 * Plays streamed PCM16 mono TTS audio received from the Phone on the TV
 * so both devices share the exact same SEA FLOW male Indian English voice.
 * Also reports live output amplitude for mascot mouth synchronization.
 */
class TtsAudioPlayer(
    private val onAmplitude: (Float) -> Unit = {}
) {
    @Volatile
    private var track: AudioTrack? = null

    @Volatile
    private var sampleRateHz: Int = 22_050

    private val lock = Any()

    fun start(sampleRate: Int, channels: Int = 1) {
        synchronized(lock) {
            stopInternal()
            sampleRateHz = sampleRate.coerceIn(8_000, 48_000)
            val channelMask = if (channels >= 2) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO
            val minBuf = AudioTrack.getMinBufferSize(
                sampleRateHz,
                channelMask,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(4096)

            val attributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(sampleRateHz)
                .setChannelMask(channelMask)
                .build()

            track = AudioTrack.Builder()
                .setAudioAttributes(attributes)
                .setAudioFormat(format)
                .setBufferSizeInBytes(minBuf * 2)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
                .also { it.play() }
        }
    }

    fun write(pcmBytes: ByteArray) {
        if (pcmBytes.isEmpty()) return
        val current = synchronized(lock) { track } ?: return
        try {
            val amp = ProsodyAnalyzer.pcm16LeAmplitude(pcmBytes)
            onAmplitude(amp)
            current.write(pcmBytes, 0, pcmBytes.size, AudioTrack.WRITE_BLOCKING)
        } catch (_: Exception) {
            // Track may have been stopped concurrently.
        }
    }

    fun finish() {
        synchronized(lock) {
            onAmplitude(0f)
            stopInternal()
        }
    }

    fun stop() = finish()

    private fun stopInternal() {
        track?.let { t ->
            try { t.pause() } catch (_: Exception) { }
            try { t.flush() } catch (_: Exception) { }
            try { t.stop() } catch (_: Exception) { }
            try { t.release() } catch (_: Exception) { }
        }
        track = null
    }
}
