package com.seaflow.shared.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.EOFException

class CompanionWireTest {
    @Test
    fun controlMessageRoundTripsWithVersionAndPayload() {
        val msg = CompanionMessage.of(CompanionConstants.MessageType.ASSISTANT_STATE) {
            put("state", AssistantState.LISTENING.name)
        }
        val raw = CompanionWire.encodeToBytes(
            CompanionFrame(CompanionConstants.FRAME_CONTROL, msg.toJsonString().toByteArray(Charsets.UTF_8))
        )
        val frame = CompanionWire.decodeFromBytes(raw)
        assertEquals(CompanionConstants.FRAME_CONTROL, frame.type)
        val parsed = CompanionMessage.parse(String(frame.payload, Charsets.UTF_8))
        assertEquals(CompanionConstants.PROTOCOL_VERSION, parsed.version)
        assertEquals(CompanionConstants.MessageType.ASSISTANT_STATE, parsed.type)
        assertEquals("LISTENING", parsed.payload.getString("state"))
    }

    @Test
    fun rejectsUnsupportedProtocolVersion() {
        val bad = """{"v":99,"type":"PING","payload":{}}"""
        assertThrows(IllegalArgumentException::class.java) {
            CompanionMessage.parse(bad)
        }
    }

    @Test
    fun rejectsMissingMandatoryEnvelopeFields() {
        assertThrows(IllegalArgumentException::class.java) {
            CompanionMessage.parse("""{"payload":{}}""")
        }
    }

    @Test
    fun audioPacketRoundTripsHeaderAndPcmSamples() {
        val samples = ShortArray(320) { i -> ((i * 53) - 8000).toShort() }
        val packet = AudioPacket(
            source = CompanionConstants.AUDIO_SOURCE_TV,
            voiced = true,
            muted = false,
            sequence = 42,
            timestampMs = 1_700_000_000_123L,
            sampleRateHz = 16_000,
            samples = samples
        )
        val encoded = CompanionWire.encodeToBytes(
            CompanionFrame(CompanionConstants.FRAME_MIC_AUDIO, packet.encode())
        )
        val decodedFrame = CompanionWire.decodeFromBytes(encoded)
        val decoded = AudioPacket.decode(decodedFrame.payload)
        assertEquals(packet, decoded)
        assertTrue(decoded.voiced)
        assertArrayEquals(samples, decoded.samples)
    }

    @Test
    fun ttsAudioChunkRoundTrips() {
        val pcm = ByteArray(1024) { (it % 127).toByte() }
        val chunk = TtsAudioChunk(utteranceIdHash = 123456, sequence = 7, pcmBytes = pcm)
        val encoded = CompanionWire.encodeToBytes(
            CompanionFrame(CompanionConstants.FRAME_TTS_AUDIO, chunk.encode())
        )
        val decoded = TtsAudioChunk.decode(CompanionWire.decodeFromBytes(encoded).payload)
        assertEquals(chunk, decoded)
    }

    @Test
    fun rejectsUnknownFrameTypeAndOversizedFrame() {
        assertThrows(IllegalArgumentException::class.java) {
            CompanionWire.decodeFromBytes(byteArrayOf(0x7F, 0, 0, 0, 0))
        }
        assertThrows(IllegalArgumentException::class.java) {
            CompanionWire.encodeToBytes(
                CompanionFrame(CompanionConstants.FRAME_CONTROL, ByteArray(CompanionConstants.MAX_CONTROL_FRAME_BYTES + 1))
            )
        }
    }

    @Test
    fun detectsTruncatedStream() {
        assertThrows(EOFException::class.java) {
            CompanionWire.readFrame(ByteArrayInputStream(byteArrayOf()))
        }
    }

    @Test
    fun appListRoundTrips() {
        val apps = listOf(
            TvAppInfo("com.google.android.youtube.tv", "YouTube", true),
            TvAppInfo("com.netflix.ninja", "Netflix", true)
        )
        val msg = CompanionMessage.parse(CompanionMessage.appListMessage(apps).toJsonString())
        assertEquals(apps, CompanionMessage.parseAppList(msg.payload))
    }
}
