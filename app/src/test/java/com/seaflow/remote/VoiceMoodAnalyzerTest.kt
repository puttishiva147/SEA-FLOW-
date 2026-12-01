package com.seaflow.remote

import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceMoodAnalyzerTest {
    @Test fun highEnergyFastSpeechIsEstimatedAsFrustrated() {
        val result = VoiceMoodAnalyzer.classify("Please do this now", 1200L, 9.2f, 10.5f)
        assertEquals(SeaflowMood.FRUSTRATED, result.mood)
    }

    @Test fun quietSlowSpeechIsEstimatedAsGentle() {
        val result = VoiceMoodAnalyzer.classify("I need some help", 2600L, 1.4f, 2.0f)
        assertEquals(SeaflowMood.GENTLE, result.mood)
    }

    @Test fun ordinarySpeechStaysNeutral() {
        val result = VoiceMoodAnalyzer.classify("Open YouTube", 1800L, 4.2f, 6.0f)
        assertEquals(SeaflowMood.NEUTRAL, result.mood)
    }
}
