package com.seaflow.shared.audio

import com.seaflow.shared.protocol.SeaflowMood
import com.seaflow.shared.voice.WavStreamHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

class AudioPipelineTest {
    @Test
    fun estimatesPitchAtSixteenKhzAndEightKhz() {
        val samples16k = ShortArray(640) { i -> (sin(2.0 * PI * 180.0 * i / 16_000) * 10_000).toInt().toShort() }
        val f16 = ProsodyAnalyzer.analyzePcm16(samples16k, 16_000)
        assertTrue(f16.voiced)
        assertEquals(180f, f16.pitchHz!!, 12f)

        val samples8k = ShortArray(320) { i -> (sin(2.0 * PI * 125.0 * i / 8_000) * 9_000).toInt().toShort() }
        val f8 = ProsodyAnalyzer.analyzePcm16(samples8k, 8_000)
        assertTrue(f8.voiced)
        assertEquals(125f, f8.pitchHz!!, 8f)
    }

    @Test
    fun silenceAndShortFramesAreUnvoiced() {
        val silence = ProsodyAnalyzer.analyzePcm16(ShortArray(640), 16_000)
        assertFalse(silence.voiced)
        assertNull(silence.pitchHz)
        assertEquals(0f, silence.rms, 0f)

        val shortFrame = ProsodyAnalyzer.analyzePcm16(ShortArray(100), 16_000)
        assertFalse(shortFrame.voiced)
    }

    @Test
    fun vadDetectsSpeechAndHoldsOverThenClears() {
        val vad = VadDetector(hangoverFrames = 2)
        val quiet = ProsodyFrame(0.004f, 0.05f, null, false)
        val speech = ProsodyFrame(0.08f, 0.12f, 160f, true)

        assertFalse(vad.process(quiet))
        assertTrue(vad.process(speech))
        assertTrue(vad.process(quiet)) // hangover 1
        assertTrue(vad.process(quiet)) // hangover 2
        assertFalse(vad.process(quiet)) // cleared
    }

    @Test
    fun moodAnalyzerHandlesEnergySpikeGuardAndDefaults() {
        assertEquals(
            SeaflowMood.FRUSTRATED,
            VoiceMoodAnalyzer.classify("Please do this now", 1200L, 9.2f, 10.5f).mood
        )
        assertEquals(
            SeaflowMood.NEUTRAL,
            VoiceMoodAnalyzer.classify("Please do this now", 1200L, 9.2f, 25.0f).mood
        )
        assertEquals(
            SeaflowMood.HAPPY,
            VoiceMoodAnalyzer.classify("Thank you that was great", 2000L, 4.5f, 6.0f).mood
        )
        assertEquals(
            SeaflowMood.CONCERNED,
            VoiceMoodAnalyzer.classify("Sorry there is a problem", 2200L, 4.0f, 5.5f).mood
        )
        assertEquals(
            SeaflowMood.GENTLE,
            VoiceMoodAnalyzer.classify("I need some help", 2600L, 1.4f, 2.0f).mood
        )
    }

    @Test
    fun wavHeaderParserExtractsPcmMetadata() {
        val pcmLen = 640
        val buf = ByteBuffer.allocate(44 + pcmLen).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("RIFF".toByteArray(Charsets.US_ASCII))
        buf.putInt(36 + pcmLen)
        buf.put("WAVE".toByteArray(Charsets.US_ASCII))
        buf.put("fmt ".toByteArray(Charsets.US_ASCII))
        buf.putInt(16)
        buf.putShort(1) // PCM
        buf.putShort(1) // mono
        buf.putInt(22_050)
        buf.putInt(22_050 * 2)
        buf.putShort(2)
        buf.putShort(16)
        buf.put("data".toByteArray(Charsets.US_ASCII))
        buf.putInt(pcmLen)
        val info = WavStreamHelper.parseHeader(buf.array())
        assertNotNull(info)
        assertEquals(22_050, info!!.sampleRateHz)
        assertEquals(1, info.channels)
        assertEquals(44, info.dataOffset)
        assertEquals(pcmLen, info.dataSize)
    }
}
