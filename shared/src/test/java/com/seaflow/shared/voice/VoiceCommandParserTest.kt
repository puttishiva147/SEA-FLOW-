package com.seaflow.shared.voice

import com.seaflow.shared.protocol.MediaAction
import com.seaflow.shared.protocol.MicSource
import com.seaflow.shared.protocol.VolumeAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceCommandParserTest {
    @Test
    fun acceptsWakePhraseVariantsIncludingSpacedSeaFlow() {
        assertEquals("open youtube", VoiceCommandParser.extractCommand("Hey SeaFlow, open YouTube", "SeaFlow"))
        assertEquals("open netflix", VoiceCommandParser.extractCommand("Hey sea flow open Netflix", "SeaFlow"))
        assertEquals("volume up", VoiceCommandParser.extractCommand("Okay SeaFlow volume up", "SeaFlow"))
        assertEquals("go home", VoiceCommandParser.extractCommand("SeaFlow: go home", "SeaFlow"))
        assertEquals("", VoiceCommandParser.extractCommand("Hey SeaFlow", "SeaFlow"))
    }

    @Test
    fun rejectsPhrasesWithoutLeadingWakeName() {
        assertNull(VoiceCommandParser.extractCommand("Open YouTube", "SeaFlow"))
        assertNull(VoiceCommandParser.extractCommand("SeaFlowbyte open YouTube", "SeaFlow"))
        assertNull(VoiceCommandParser.extractCommand("Hello SeaFlow, open YouTube", "SeaFlow"))
        assertNull(VoiceCommandParser.extractCommand("Hey SeaFlow, open YouTube", "  "))
    }

    @Test
    fun parsesCoreTvNavigationVolumeMediaAndApps() {
        assertEquals(ParsedCommand.WakeOnly, VoiceCommandParser.parse(""))

        val launchYt = VoiceCommandParser.parse("open youtube") as ParsedCommand.LaunchApp
        assertEquals("youtube", launchYt.appQuery)
        assertEquals("https://www.youtube.com", launchYt.fallbackUrl)

        val volSet = VoiceCommandParser.parse("set volume to 35") as ParsedCommand.VolumeCommand
        assertEquals(VolumeAction.SET, volSet.action)
        assertEquals(35, volSet.levelPercent)

        assertEquals(VolumeAction.UP, (VoiceCommandParser.parse("volume up") as ParsedCommand.VolumeCommand).action)
        assertEquals(VolumeAction.MUTE, (VoiceCommandParser.parse("mute") as ParsedCommand.VolumeCommand).action)
        assertEquals(VolumeAction.UNMUTE, (VoiceCommandParser.parse("unmute") as ParsedCommand.VolumeCommand).action)

        assertEquals(MediaAction.PAUSE, (VoiceCommandParser.parse("pause") as ParsedCommand.MediaCommand).action)
        assertEquals(MediaAction.NEXT, (VoiceCommandParser.parse("skip") as ParsedCommand.MediaCommand).action)
        assertEquals(MediaAction.PREVIOUS, (VoiceCommandParser.parse("previous") as ParsedCommand.MediaCommand).action)

        assertEquals(VoiceCommandParser.KEY_HOME, (VoiceCommandParser.parse("go home") as ParsedCommand.KeyAction).keyCode)
        assertEquals(VoiceCommandParser.KEY_BACK, (VoiceCommandParser.parse("go back") as ParsedCommand.KeyAction).keyCode)
        assertEquals(MicSource.TV, (VoiceCommandParser.parse("switch to tv mic") as ParsedCommand.SelectMic).source)
        assertEquals(MicSource.MUTED, (VoiceCommandParser.parse("mute microphone") as ParsedCommand.SelectMic).source)

        val web = VoiceCommandParser.parse("open website example.com") as ParsedCommand.LaunchUrl
        assertEquals("https://example.com", web.url)

        val unknown = VoiceCommandParser.parse("do a backflip")
        assertTrue(unknown is ParsedCommand.Unknown)
    }

    @Test
    fun acceptsFuzzyAsrWakeSpellings() {
        assertEquals("open youtube", VoiceCommandParser.extractCommand("Hey c flow open YouTube", "SeaFlow"))
        assertEquals("volume up", VoiceCommandParser.extractCommand("Hey see flow, volume up", "SeaFlow"))
        assertEquals("pause", VoiceCommandParser.extractCommand("Ok c-flow pause", "SeaFlow"))
    }

    @Test
    fun parsesHinglishAndDirectPushToTalkCommands() {
        val ytHinglish = VoiceCommandParser.parse("youtube kholo") as ParsedCommand.LaunchApp
        assertEquals("youtube", ytHinglish.appQuery)
        assertEquals("https://www.youtube.com", ytHinglish.fallbackUrl)

        val bareApp = VoiceCommandParser.parse("netflix") as ParsedCommand.LaunchApp
        assertEquals("netflix", bareApp.appQuery)

        assertEquals(VolumeAction.UP, (VoiceCommandParser.parse("awaz badhao") as ParsedCommand.VolumeCommand).action)
        assertEquals(VolumeAction.DOWN, (VoiceCommandParser.parse("volume kam") as ParsedCommand.VolumeCommand).action)
        assertEquals(VolumeAction.MUTE, (VoiceCommandParser.parse("chup karo") as ParsedCommand.VolumeCommand).action)
        assertEquals(MediaAction.PAUSE, (VoiceCommandParser.parse("ruko") as ParsedCommand.MediaCommand).action)
        assertEquals(VoiceCommandParser.KEY_HOME, (VoiceCommandParser.parse("home jao") as ParsedCommand.KeyAction).keyCode)
        assertEquals(VoiceCommandParser.KEY_BACK, (VoiceCommandParser.parse("piche jao") as ParsedCommand.KeyAction).keyCode)
        assertEquals("open youtube", VoiceCommandParser.stripOptionalWakePhrase("open YouTube", "SeaFlow"))
    }
}
