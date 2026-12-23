package com.seaflow.shared.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import com.seaflow.shared.protocol.AudioEffectsStatus
import com.seaflow.shared.protocol.AudioPacket
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Explicit, foreground-session PCM16 mono capture for SEA FLOW (Phone or TV).
 * Attaches hardware NoiseSuppressor, AcousticEchoCanceler, and AutomaticGainControl
 * when available on the device, runs adaptive VAD, supports instant mute without
 * tearing down the AudioRecord session, and emits framed AudioPackets.
 */
class SeaflowAudioCapture(
    private val sourceId: Byte,
    private val sampleRateHz: Int = 16_000,
    private val onPacket: (AudioPacket, ProsodyFrame) -> Unit,
    private val onEffectsChanged: (AudioEffectsStatus) -> Unit = {},
    private val onStatus: (String) -> Unit = {}
) {
    private val running = AtomicBoolean(false)
    private val muted = AtomicBoolean(false)
    private val sequence = AtomicInteger(0)
    private val vad = VadDetector()

    @Volatile
    var effectsStatus: AudioEffectsStatus = AudioEffectsStatus()
        private set

    @Volatile
    private var recorder: AudioRecord? = null

    @Volatile
    private var effects: List<AudioEffect> = emptyList()

    private var worker: Thread? = null

    fun setMuted(isMuted: Boolean) {
        muted.set(isMuted)
        if (isMuted) vad.reset()
    }

    fun isMuted(): Boolean = muted.get()

    fun isRunning(): Boolean = running.get()

    fun start() {
        if (!running.compareAndSet(false, true)) return
        sequence.set(0)
        vad.reset()
        worker = Thread({ captureLoop() }, "seaflow-pcm-capture").apply {
            isDaemon = true
            start()
        }
    }

    @SuppressLint("MissingPermission")
    private fun captureLoop() {
        val frameSamples = sampleRateHz / 50 // 20 ms frame (320 samples @ 16 kHz)
        val minBuffer = AudioRecord.getMinBufferSize(
            sampleRateHz,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuffer <= 0) {
            running.set(false)
            onStatus("PCM capture unsupported on this device (buffer query failed).")
            return
        }

        var audioRecord: AudioRecord? = null
        try {
            audioRecord = AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                sampleRateHz,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuffer * 2, frameSamples * 4)
            )
            if (audioRecord.state != AudioRecord.STATE_INITIALIZED) {
                throw IllegalStateException("Microphone could not be initialized.")
            }
            recorder = audioRecord

            val attached = mutableListOf<AudioEffect>()
            fun attach(effect: AudioEffect?) {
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

            effectsStatus = AudioEffectsStatus(
                noiseSuppressor = attached.any { it is NoiseSuppressor && it.enabled },
                echoCanceler = attached.any { it is AcousticEchoCanceler && it.enabled },
                automaticGainControl = attached.any { it is AutomaticGainControl && it.enabled }
            )
            onEffectsChanged(effectsStatus)
            onStatus(
                "Mic active · NS ${flag(effectsStatus.noiseSuppressor)} · AEC ${flag(effectsStatus.echoCanceler)} · AGC ${flag(effectsStatus.automaticGainControl)}"
            )

            audioRecord.startRecording()
            val frame = ShortArray(frameSamples)
            while (running.get()) {
                val count = audioRecord.read(frame, 0, frame.size, AudioRecord.READ_BLOCKING)
                if (count > 0) {
                    val isMutedNow = muted.get()
                    val samples = if (isMutedNow) {
                        ShortArray(count)
                    } else if (count == frame.size) {
                        frame.copyOf()
                    } else {
                        frame.copyOf(count)
                    }
                    val prosody = if (isMutedNow) {
                        ProsodyFrame(0f, 0f, null, false, 0f)
                    } else {
                        ProsodyAnalyzer.analyzePcm16(samples, sampleRateHz)
                    }
                    val voiced = !isMutedNow && vad.process(prosody)
                    val packet = AudioPacket(
                        source = sourceId,
                        voiced = voiced,
                        muted = isMutedNow,
                        sequence = sequence.getAndIncrement(),
                        timestampMs = System.currentTimeMillis(),
                        sampleRateHz = sampleRateHz,
                        samples = samples
                    )
                    onPacket(packet, prosody)
                } else if (count < 0) {
                    onStatus("Microphone read error (code $count).")
                    break
                }
            }
        } catch (_: SecurityException) {
            onStatus("Microphone permission is required for voice capture.")
        } catch (error: Exception) {
            onStatus("Audio capture stopped: ${error.localizedMessage ?: "unknown error"}")
        } finally {
            running.set(false)
            try { audioRecord?.stop() } catch (_: Exception) { }
            try { audioRecord?.release() } catch (_: Exception) { }
            recorder = null
            effects.forEach { try { it.release() } catch (_: Exception) { } }
            effects = emptyList()
            effectsStatus = AudioEffectsStatus()
            onEffectsChanged(effectsStatus)
            onStatus("Microphone capture stopped.")
        }
    }

    fun stop() {
        running.set(false)
        try { recorder?.stop() } catch (_: Exception) { }
        worker?.interrupt()
        worker = null
    }

    private fun flag(enabled: Boolean): String = if (enabled) "ON" else "OFF"
}
