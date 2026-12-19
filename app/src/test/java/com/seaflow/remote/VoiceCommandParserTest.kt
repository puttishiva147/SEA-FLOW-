package com.seaflow.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VoiceCommandParserTest {
    @Test
    fun acceptsNicknameWithNaturalWakePrefixes() {
        assertEquals("open youtube", VoiceCommandParser.extractCommand("Hey SeaFlow, open YouTube", "SeaFlow"))
        assertEquals("volume up", VoiceCommandParser.extractCommand("Okay SeaFlow volume up", "SeaFlow"))
        assertEquals("go home", VoiceCommandParser.extractCommand("SeaFlow: go home", "SeaFlow"))
    }

    @Test
    fun acceptsWakeWordWithoutCommandAsAnAssistantPrompt() {
        assertEquals("", VoiceCommandParser.extractCommand("Hey SeaFlow", "SeaFlow"))
        assertEquals("", VoiceCommandParser.extractCommand("SeaFlow,", "SeaFlow"))
    }

    @Test
    fun rejectsPhrasesWithoutACompleteLeadingNickname() {
        assertNull(VoiceCommandParser.extractCommand("Open YouTube", "SeaFlow"))
        assertNull(VoiceCommandParser.extractCommand("SeaFlowbyte open YouTube", "SeaFlow"))
        assertNull(VoiceCommandParser.extractCommand("Hello SeaFlow, open YouTube", "SeaFlow"))
    }

    @Test
    fun rejectsBlankNickname() {
        assertNull(VoiceCommandParser.extractCommand("Hey SeaFlow, open YouTube", " "))
    }
}
