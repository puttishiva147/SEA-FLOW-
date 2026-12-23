package com.seaflow.shared.voice

import com.seaflow.shared.protocol.SeaflowMood
import org.junit.Assert.assertTrue
import org.junit.Test

class SeaflowVoiceProfileTest {
    @Test
    fun prefersMaleIndianEnglishLocalVoice() {
        val maleEnIn = SeaflowVoiceProfile.VoiceSpec("en-in-x-ene-local", "en-IN", 400, false)
        val femaleEnIn = SeaflowVoiceProfile.VoiceSpec("en-in-x-ena-local", "en-IN", 400, false)
        val maleEnUs = SeaflowVoiceProfile.VoiceSpec("en-us-x-iom-local", "en-US", 400, false)
        val otherLang = SeaflowVoiceProfile.VoiceSpec("fr-fr-x-vlf-local", "fr-FR", 400, false)

        val sMaleIn = SeaflowVoiceProfile.scoreVoiceCandidate(maleEnIn)
        val sFemaleIn = SeaflowVoiceProfile.scoreVoiceCandidate(femaleEnIn)
        val sMaleUs = SeaflowVoiceProfile.scoreVoiceCandidate(maleEnUs)
        val sOther = SeaflowVoiceProfile.scoreVoiceCandidate(otherLang)

        assertTrue(sMaleIn > sFemaleIn)
        assertTrue(sMaleIn > sMaleUs)
        assertTrue(sOther < 0)
    }

    @Test
    fun deliveryParamsRemainDeepAndMeasured() {
        val neutral = SeaflowVoiceProfile.deliveryForMood(SeaflowMood.NEUTRAL)
        val gentle = SeaflowVoiceProfile.deliveryForMood(SeaflowMood.FRUSTRATED)
        assertTrue(neutral.pitch < 0.90f)
        assertTrue(gentle.pitch < neutral.pitch)
        assertTrue(gentle.speechRate < neutral.speechRate)
    }
}
