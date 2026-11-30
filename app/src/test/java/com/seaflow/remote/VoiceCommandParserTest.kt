package com.seaflow.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VoiceCommandParserTest {
    @Test
    fun acceptsNicknameWithNaturalWakePrefixes() {
        assertEquals("open youtube", VoiceCommandParser.extractCommand("Hey Nexa, open YouTube", "Nexa"))
        assertEquals("volume up", VoiceCommandParser.extractCommand("Okay Nexa volume up", "Nexa"))
        assertEquals("go home", VoiceCommandParser.extractCommand("Nexa: go home", "Nexa"))
    }

    @Test
    fun rejectsPhrasesWithoutACompleteLeadingNickname() {
        assertNull(VoiceCommandParser.extractCommand("Open YouTube", "Nexa"))
        assertNull(VoiceCommandParser.extractCommand("Nexabyte open YouTube", "Nexa"))
        assertNull(VoiceCommandParser.extractCommand("Hello Nexa, open YouTube", "Nexa"))
    }

    @Test
    fun rejectsBlankNickname() {
        assertNull(VoiceCommandParser.extractCommand("Hey Nexa, open YouTube", " "))
    }
}
