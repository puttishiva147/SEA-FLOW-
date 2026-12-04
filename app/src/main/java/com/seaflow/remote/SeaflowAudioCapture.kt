package com.seaflow.remote

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Explicit, foreground-session PCM capture for SEAFLOW.
 *
 * Unlike SpeechRecognizer callbacks, this exposes real PCM frames so acoustic
 * analysis and a future authenticated audio transport can consume the same data.
 * Android audio effects are optional: support varies by device and audio route.
 */
internal class SeaflowAudioCapture(
    private val onFrame: (ShortArray, ProsodyFrame) -> Unit,
    private val onStatus: (String) -> Unit
) {
    data class EffectsStatus(
        val noiseSuppressor: Boolean,
        val echoCanceler: Boolean,
        val automaticGainControl: Boolean
    )

    @Volatile var effectsStatus = EffectsStatus(false, false, false)
        private set

    private val running = AtomicBoolean(false)
    @Volatile private var recorder: AudioRecord? = null
    @Volatile private var effects: List<android.media.audiofx.AudioEffect> = emptyList()
    private var worker: Thread? = null

    fun start() {
        if (!running.compareAndSet(false, true)) return
        worker = Thread({ captureLoop() }, "seaflow-pcm-capture").apply {
            isDaemon = true
            start()
        }
    }

    private fun captureLoop() {
        val sampleRate = 16_000
        val frameSamples = 320 // 20 ms at 16 kHz
        val minBuffer = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuffer <= 0) {
            running.set(false)
            onStatus("PCM capture is unsupported on this device (buffer query failed).")
            return
        }

        var audioRecord: AudioRecord? = null
        try {
            audioRecord = AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuffer * 2, frameSamples * 4)
            )
            if (audioRecord.state != AudioRecord.STATE_INITIALIZED) {
                throw IllegalStateException("Microphone could not be initialized.")
            }
            recorder = audioRecord
            val attached = mutableListOf<android.media.audiofx.AudioEffect>()
            fun attach(effect: android.media.audiofx.AudioEffect?) {
                if (effect == null) return
                try {
                    effect.enabled = true
                    attached += effect
                } catch (_: Exception) {
                    try { effect.release() } catch (_: Exception) { }
                }
            }
            attach(if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(audioRecord.audioSessionId) else null)
            attach(if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(audioRecord.audioSessionId) else null)
            attach(if (AutomaticGainControl.isAvailable()) AutomaticGainControl.create(audioRecord.audioSessionId) else null)
            effects = attached
            effectsStatus = EffectsStatus(
                attached.any { it is NoiseSuppressor && it.enabled },
                attached.any { it is AcousticEchoCanceler && it.enabled },
                attached.any { it is AutomaticGainControl && it.enabled }
            )
            onStatus("Microphone active · NS ${effectsStatus.noiseSuppressor} · AEC ${effectsStatus.echoCanceler} · AGC ${effectsStatus.automaticGainControl}")
            audioRecord.startRecording()
            val frame = ShortArray(frameSamples)
            while (running.get()) {
                val count = audioRecord.read(frame, 0, frame.size, AudioRecord.READ_BLOCKING)
                if (count > 0) {
                    val samples = if (count == frame.size) frame.copyOf() else frame.copyOf(count)
                    val analysis = ProsodyAnalyzer.analyzePcm16(samples, sampleRate)
                    onFrame(samples, analysis)
                } else if (count < 0) {
                    onStatus("Microphone read failed (code $count).")
                    break
                }
            }
        } catch (error: SecurityException) {
            onStatus("Microphone permission is required before starting voice capture.")
        } catch (error: Exception) {
            onStatus("PCM capture stopped: ${error.localizedMessage ?: "unknown error"}")
        } finally {
            running.set(false)
            try { audioRecord?.stop() } catch (_: Exception) { }
            try { audioRecord?.release() } catch (_: Exception) { }
            recorder = null
            effects.forEach { try { it.release() } catch (_: Exception) { } }
            effects = emptyList()
            effectsStatus = EffectsStatus(false, false, false)
            onStatus("Microphone capture stopped.")
        }
    }

    fun stop() {
        running.set(false)
        try { recorder?.stop() } catch (_: Exception) { }
        worker?.interrupt()
        worker = null
    }
}
