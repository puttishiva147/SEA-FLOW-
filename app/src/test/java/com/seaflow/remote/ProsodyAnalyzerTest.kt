package com.seaflow.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class ProsodyAnalyzerTest {
    @Test fun estimatesFundamentalFrequencyFromPcm() {
        val rate = 16_000
        val frequency = 180.0
        val samples = ShortArray(640) { i ->
            (sin(2.0 * PI * frequency * i / rate) * 12_000).toInt().toShort()
        }
        val result = ProsodyAnalyzer.analyzePcm16(samples, rate)
        assertTrue(result.voiced)
        assertEquals(180f, result.pitchHz!!, 12f)
    }

    @Test fun estimatesPitchAtEightKhz() {
        val rate = 8_000
        val frequency = 125.0
        val samples = ShortArray(320) { i ->
            (sin(2.0 * PI * frequency * i / rate) * 9_000).toInt().toShort()
        }
        val result = ProsodyAnalyzer.analyzePcm16(samples, rate)
        assertTrue(result.voiced)
        assertEquals(frequency.toFloat(), result.pitchHz!!, 8f)
    }

    @Test fun silenceIsNotReportedAsVoiced() {
        val result = ProsodyAnalyzer.analyzePcm16(ShortArray(640), 16_000)
        assertFalse(result.voiced)
        assertNull(result.pitchHz)
        assertEquals(0f, result.rms, 0f)
    }

    @Test fun shortFramesReturnUnvoicedInsteadOfThrowing() {
        val result = ProsodyAnalyzer.analyzePcm16(ShortArray(100), 16_000)
        assertFalse(result.voiced)
        assertNull(result.pitchHz)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsUnsupportedSampleRate() {
        ProsodyAnalyzer.analyzePcm16(ShortArray(640), 4_000)
    }
}
