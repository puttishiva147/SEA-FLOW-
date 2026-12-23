package com.seaflow.shared.protocol

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Framed binary transport used over the mutual-TLS SEA FLOW companion socket.
 *
 * Frame layout:
 *  - 1 byte: frame type (0x01 control JSON, 0x02 mic PCM16 packet, 0x03 TTS PCM16 chunk)
 *  - 4 bytes (big-endian int): payload byte length
 *  - N bytes: payload
 */
data class CompanionFrame(
    val type: Byte,
    val payload: ByteArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CompanionFrame) return false
        return type == other.type && payload.contentEquals(other.payload)
    }

    override fun hashCode(): Int = 31 * type.toInt() + payload.contentHashCode()
}

/**
 * Structured PCM16 mono audio packet carried inside FRAME_MIC_AUDIO.
 * Header is 20 bytes big-endian:
 *  - source (1 byte): AUDIO_SOURCE_PHONE or AUDIO_SOURCE_TV
 *  - flags (1 byte): bit 0 = voiced (VAD), bit 1 = muted silence marker
 *  - sampleCount (2 bytes unsigned short)
 *  - sequence (4 bytes int)
 *  - timestampMs (8 bytes long)
 *  - sampleRateHz (4 bytes int)
 */
data class AudioPacket(
    val source: Byte,
    val voiced: Boolean,
    val muted: Boolean,
    val sequence: Int,
    val timestampMs: Long,
    val sampleRateHz: Int,
    val samples: ShortArray
) {
    fun encode(): ByteArray {
        require(samples.size <= MAX_SAMPLES_PER_PACKET) {
            "Audio packet exceeds max samples ($MAX_SAMPLES_PER_PACKET)."
        }
        val buffer = ByteBuffer.allocate(HEADER_BYTES + samples.size * 2)
            .order(ByteOrder.BIG_ENDIAN)
        val flags = (if (voiced) FLAG_VOICED else 0) or (if (muted) FLAG_MUTED else 0)
        buffer.put(source)
        buffer.put(flags.toByte())
        buffer.putShort(samples.size.toShort())
        buffer.putInt(sequence)
        buffer.putLong(timestampMs)
        buffer.putInt(sampleRateHz)
        for (sample in samples) {
            buffer.putShort(sample)
        }
        return buffer.array()
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AudioPacket) return false
        return source == other.source &&
            voiced == other.voiced &&
            muted == other.muted &&
            sequence == other.sequence &&
            timestampMs == other.timestampMs &&
            sampleRateHz == other.sampleRateHz &&
            samples.contentEquals(other.samples)
    }

    override fun hashCode(): Int {
        var result = source.toInt()
        result = 31 * result + voiced.hashCode()
        result = 31 * result + muted.hashCode()
        result = 31 * result + sequence
        result = 31 * result + timestampMs.hashCode()
        result = 31 * result + sampleRateHz
        result = 31 * result + samples.contentHashCode()
        return result
    }

    companion object {
        const val HEADER_BYTES = 20
        const val MAX_SAMPLES_PER_PACKET = 4096
        private const val FLAG_VOICED = 0x01
        private const val FLAG_MUTED = 0x02

        fun decode(payload: ByteArray): AudioPacket {
            require(payload.size >= HEADER_BYTES) { "Audio packet too short: ${payload.size} bytes." }
            val buffer = ByteBuffer.wrap(payload).order(ByteOrder.BIG_ENDIAN)
            val source = buffer.get()
            require(source == CompanionConstants.AUDIO_SOURCE_PHONE || source == CompanionConstants.AUDIO_SOURCE_TV) {
                "Unsupported audio source id: $source"
            }
            val flags = buffer.get().toInt() and 0xFF
            val sampleCount = buffer.short.toInt() and 0xFFFF
            require(sampleCount <= MAX_SAMPLES_PER_PACKET) { "Audio sample count too large: $sampleCount" }
            val expectedBytes = HEADER_BYTES + sampleCount * 2
            require(payload.size == expectedBytes) {
                "Audio packet size mismatch: expected $expectedBytes, got ${payload.size}."
            }
            val sequence = buffer.int
            val timestampMs = buffer.long
            val sampleRateHz = buffer.int
            require(sampleRateHz in 8_000..48_000) { "Unsupported sample rate: $sampleRateHz" }
            val samples = ShortArray(sampleCount) { buffer.short }
            return AudioPacket(
                source = source,
                voiced = (flags and FLAG_VOICED) != 0,
                muted = (flags and FLAG_MUTED) != 0,
                sequence = sequence,
                timestampMs = timestampMs,
                sampleRateHz = sampleRateHz,
                samples = samples
            )
        }
    }
}

/** Synthesized TTS audio chunk streamed from Phone to TV so both share SEA FLOW's voice. */
data class TtsAudioChunk(
    val utteranceIdHash: Int,
    val sequence: Int,
    val pcmBytes: ByteArray
) {
    fun encode(): ByteArray {
        require(pcmBytes.size + HEADER_BYTES <= CompanionConstants.MAX_TTS_FRAME_BYTES) {
            "TTS audio chunk exceeds maximum frame size."
        }
        val buffer = ByteBuffer.allocate(HEADER_BYTES + pcmBytes.size).order(ByteOrder.BIG_ENDIAN)
        buffer.putInt(utteranceIdHash)
        buffer.putInt(sequence)
        buffer.put(pcmBytes)
        return buffer.array()
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is TtsAudioChunk) return false
        return utteranceIdHash == other.utteranceIdHash &&
            sequence == other.sequence &&
            pcmBytes.contentEquals(other.pcmBytes)
    }

    override fun hashCode(): Int {
        var result = utteranceIdHash
        result = 31 * result + sequence
        result = 31 * result + pcmBytes.contentHashCode()
        return result
    }

    companion object {
        const val HEADER_BYTES = 8

        fun decode(payload: ByteArray): TtsAudioChunk {
            require(payload.size >= HEADER_BYTES) { "TTS chunk too short." }
            val buffer = ByteBuffer.wrap(payload).order(ByteOrder.BIG_ENDIAN)
            val hash = buffer.int
            val seq = buffer.int
            val bytes = ByteArray(payload.size - HEADER_BYTES)
            buffer.get(bytes)
            return TtsAudioChunk(hash, seq, bytes)
        }
    }
}

object CompanionWire {
    fun writeFrame(output: OutputStream, frame: CompanionFrame) {
        val max = maxBytesFor(frame.type)
        require(frame.payload.size in 0..max) {
            "Frame payload size ${frame.payload.size} out of bounds for type ${frame.type} (max $max)."
        }
        val dataOut = DataOutputStream(output)
        dataOut.writeByte(frame.type.toInt())
        dataOut.writeInt(frame.payload.size)
        if (frame.payload.isNotEmpty()) {
            dataOut.write(frame.payload)
        }
        dataOut.flush()
    }

    fun readFrame(input: InputStream): CompanionFrame {
        val dataIn = DataInputStream(input)
        val typeInt = input.read()
        if (typeInt < 0) throw EOFException("Companion stream closed.")
        val type = typeInt.toByte()
        val max = maxBytesFor(type)
        val length = dataIn.readInt()
        require(length in 0..max) {
            "Invalid frame length $length for type $type (max $max)."
        }
        val payload = ByteArray(length)
        if (length > 0) {
            dataIn.readFully(payload)
        }
        return CompanionFrame(type, payload)
    }

    fun writeControl(output: OutputStream, jsonUtf8: String) {
        val bytes = jsonUtf8.toByteArray(Charsets.UTF_8)
        writeFrame(output, CompanionFrame(CompanionConstants.FRAME_CONTROL, bytes))
    }

    fun writeAudio(output: OutputStream, packet: AudioPacket) {
        writeFrame(output, CompanionFrame(CompanionConstants.FRAME_MIC_AUDIO, packet.encode()))
    }

    fun writeTtsChunk(output: OutputStream, chunk: TtsAudioChunk) {
        writeFrame(output, CompanionFrame(CompanionConstants.FRAME_TTS_AUDIO, chunk.encode()))
    }

    fun encodeToBytes(frame: CompanionFrame): ByteArray {
        val out = ByteArrayOutputStream()
        writeFrame(out, frame)
        return out.toByteArray()
    }

    fun decodeFromBytes(bytes: ByteArray): CompanionFrame =
        readFrame(ByteArrayInputStream(bytes))

    private fun maxBytesFor(type: Byte): Int = when (type) {
        CompanionConstants.FRAME_CONTROL -> CompanionConstants.MAX_CONTROL_FRAME_BYTES
        CompanionConstants.FRAME_MIC_AUDIO -> CompanionConstants.MAX_AUDIO_FRAME_BYTES
        CompanionConstants.FRAME_TTS_AUDIO -> CompanionConstants.MAX_TTS_FRAME_BYTES
        else -> throw IllegalArgumentException("Unknown companion frame type: $type")
    }
}
