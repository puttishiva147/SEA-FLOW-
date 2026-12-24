package com.seaflow.shared.voice

import com.seaflow.shared.protocol.MediaAction
import com.seaflow.shared.protocol.MicSource
import com.seaflow.shared.protocol.VolumeAction
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Structured intent parsed from a wake-phrase-gated or direct Push-to-Talk command. */
sealed class ParsedCommand {
    data object WakeOnly : ParsedCommand()
    data class AssistantReply(val text: String) : ParsedCommand()
    data class KeyAction(val keyCode: Int, val label: String, val reply: String) : ParsedCommand()
    data class VolumeCommand(val action: VolumeAction, val levelPercent: Int? = null, val reply: String) : ParsedCommand()
    data class MediaCommand(val action: MediaAction, val reply: String) : ParsedCommand()
    data class LaunchApp(val appQuery: String, val fallbackUrl: String?, val reply: String) : ParsedCommand()
    data class LaunchUrl(val url: String, val reply: String) : ParsedCommand()
    data class SelectMic(val source: MicSource, val reply: String) : ParsedCommand()
    data class TypeText(val text: String, val reply: String) : ParsedCommand()
    data class Unknown(val rawCommand: String) : ParsedCommand()
}

/**
 * Extracts commands for the wake phrase (default "Hey SeaFlow"), tolerating common
 * Google SpeechRecognizer phonetic splits ("hey sea flow", "hey c flow", "hey see flow",
 * "hey siri flow", "hi c-flow"), and parses English + Hinglish TV voice commands.
 */
object VoiceCommandParser {
    const val DEFAULT_WAKE_NAME = "SeaFlow"

    const val KEY_HOME = 3
    const val KEY_BACK = 4
    const val KEY_DPAD_UP = 19
    const val KEY_DPAD_DOWN = 20
    const val KEY_DPAD_LEFT = 21
    const val KEY_DPAD_RIGHT = 22
    const val KEY_DPAD_CENTER = 23
    const val KEY_VOLUME_UP = 24
    const val KEY_VOLUME_DOWN = 25
    const val KEY_MENU = 82
    const val KEY_MEDIA_PLAY_PAUSE = 85
    const val KEY_VOLUME_MUTE = 164
    const val KEY_CHANNEL_UP = 166
    const val KEY_CHANNEL_DOWN = 167
    const val KEY_SETTINGS = 176
    const val KEY_TV_POWER = 177

    private val knownAppUrls = linkedMapOf(
        "youtube music" to "https://music.youtube.com",
        "yt music" to "https://music.youtube.com",
        "youtube" to "https://www.youtube.com",
        "you tube" to "https://www.youtube.com",
        "netflix" to "https://www.netflix.com",
        "prime video" to "https://www.primevideo.com",
        "amazon prime" to "https://www.primevideo.com",
        "prime" to "https://www.primevideo.com",
        "jiohotstar" to "https://www.hotstar.com",
        "jio hotstar" to "https://www.hotstar.com",
        "hotstar" to "https://www.hotstar.com",
        "disney plus" to "https://www.hotstar.com",
        "spotify" to "https://open.spotify.com",
        "sonyliv" to "https://www.sonyliv.com",
        "sony liv" to "https://www.sonyliv.com",
        "zee5" to "https://www.zee5.com",
        "jiocinema" to "https://www.jiocinema.com",
        "jio cinema" to "https://www.jiocinema.com",
        "chatgpt" to "https://chatgpt.com/",
        "chat gpt" to "https://chatgpt.com/",
        "gemini" to "https://gemini.google.com/",
        "google" to "https://www.google.com",
        "play store" to "https://play.google.com/store"
    )

    fun extractCommand(phrase: String, nickname: String = DEFAULT_WAKE_NAME): String? {
        val wakeName = nickname.trim()
        if (wakeName.isEmpty()) return null

        // Tolerate common ASR spellings for "SeaFlow" while rejecting unrelated substrings like "SeaFlowbyte".
        val wakeAlternation = if (wakeName.equals("SeaFlow", ignoreCase = true)) {
            "(?:seaflow|seeflow|cflow|sea\\s+flow|see\\s+flow|c\\s+flow|c-flow|si\\s+flow|she\\s+flow|sea\\s+low)"
        } else {
            Regex.escape(wakeName)
        }
        val wakePattern = Regex(
            "^(?:(?:hey|hi|okay|ok|hello\\s+hey)\\s+)?$wakeAlternation(?=$|[\\s,:;.])",
            RegexOption.IGNORE_CASE
        )
        val trimmed = phrase.trim()
        val match = wakePattern.find(trimmed) ?: return null
        return trimmed
            .substring(match.range.last + 1)
            .trim()
            .trimStart(',', ':', '.', ';')
            .trim()
            .lowercase(Locale.ROOT)
    }

    /** Strips an optional wake phrase for Push-to-Talk direct commands. */
    fun stripOptionalWakePhrase(phrase: String, nickname: String = DEFAULT_WAKE_NAME): String =
        extractCommand(phrase, nickname) ?: phrase.trim().lowercase(Locale.ROOT)

    fun parse(command: String, nowMs: Long = System.currentTimeMillis()): ParsedCommand {
        val clean = command.trim().lowercase(Locale.ROOT)
            .replace(Regex("[.!?]+$"), "")
            .trim()
        if (clean.isEmpty()) return ParsedCommand.WakeOnly

        // Normalize Hinglish suffix app opens like "youtube kholo" / "netflix chalao" / "spotify open karo"
        val hinglishOpen = Regex("^(.+?)\\s+(?:kholo|khol\\s+do|open\\s+karo|chalao|chala\\s+do)$").find(clean)
        if (hinglishOpen != null) {
            val target = hinglishOpen.groupValues[1].trim()
            val fallback = knownAppUrls.entries.firstOrNull { (k, _) -> target == k || target.contains(k) }?.value
            if (target.isNotEmpty() && !target.contains("volume") && !target.contains("awaz")) {
                return ParsedCommand.LaunchApp(
                    appQuery = target,
                    fallbackUrl = fallback,
                    reply = "Opening ${target.replaceFirstChar { it.uppercase() }}."
                )
            }
        }

        return when {
            // Conversational / identity replies
            clean == "hello" || clean == "hi" || clean == "hey" || clean == "namaste" ->
                ParsedCommand.AssistantReply("Hello! I'm SEA FLOW. What would you like me to play or open?")
            clean.contains("who are you") || clean.contains("your name") || clean.contains("kaun ho") ->
                ParsedCommand.AssistantReply("I'm SEA FLOW, your connected phone and television voice assistant by Shiva Technologies Group.")
            clean.contains("how are you") || clean.contains("kaise ho") ->
                ParsedCommand.AssistantReply("All systems are ready. What would you like on your TV?")
            clean.contains("what time") || clean == "time" || clean.contains("kitne baje") -> {
                val time = SimpleDateFormat("h:mm a", Locale("en", "IN")).format(Date(nowMs))
                ParsedCommand.AssistantReply("It is $time.")
            }
            clean.contains("what date") || clean.contains("today's date") || clean == "date" -> {
                val date = SimpleDateFormat("EEEE, d MMMM", Locale("en", "IN")).format(Date(nowMs))
                ParsedCommand.AssistantReply("Today is $date.")
            }
            clean.contains("what can you do") || clean == "help" || clean.contains("help me") ->
                ParsedCommand.AssistantReply(
                    "I can launch TV apps like YouTube or Netflix, navigate menus, adjust volume, control playback, search the web, and switch between phone and TV microphones."
                )

            // Microphone selection & mute
            clean.contains("mute mic") || clean.contains("mute microphone") || clean.contains("mic band") ->
                ParsedCommand.SelectMic(MicSource.MUTED, "Microphone muted.")
            clean.contains("use tv mic") || clean.contains("switch to tv mic") || clean.contains("tv microphone") ->
                ParsedCommand.SelectMic(MicSource.TV, "Switched active microphone to TV.")
            clean.contains("use phone mic") || clean.contains("switch to phone mic") || clean.contains("phone microphone") ->
                ParsedCommand.SelectMic(MicSource.PHONE, "Switched active microphone to Phone.")
            clean.contains("auto mic") || clean.contains("automatic mic") ->
                ParsedCommand.SelectMic(MicSource.AUTO, "Automatic microphone selection enabled.")

            // Volume controls (English + Hinglish)
            clean.contains("unmute") || clean.contains("awaz kholo") ->
                ParsedCommand.VolumeCommand(VolumeAction.UNMUTE, reply = "TV unmuted.")
            clean.contains("mute") || clean.contains("chup karo") || clean.contains("awaz band") ->
                ParsedCommand.VolumeCommand(VolumeAction.MUTE, reply = "TV muted.")
            Regex("(?:set\\s+)?(?:volume|awaz)\\s+(?:to\\s+)?(\\d{1,3})").find(clean) != null -> {
                val level = Regex("(?:set\\s+)?(?:volume|awaz)\\s+(?:to\\s+)?(\\d{1,3})")
                    .find(clean)!!.groupValues[1].toInt().coerceIn(0, 100)
                ParsedCommand.VolumeCommand(VolumeAction.SET, level, "Setting TV volume to $level percent.")
            }
            clean.contains("volume up") || clean.contains("louder") || clean.contains("increase volume") ||
                clean.contains("volume badhao") || clean.contains("awaz badhao") || clean.contains("sound badhao") ||
                clean.contains("tez karo") ->
                ParsedCommand.VolumeCommand(VolumeAction.UP, reply = "Volume up.")
            clean.contains("volume down") || clean.contains("quieter") || clean.contains("decrease volume") ||
                clean.contains("lower volume") || clean.contains("volume kam") || clean.contains("awaz kam") ||
                clean.contains("sound kam") || clean.contains("dheere karo") ->
                ParsedCommand.VolumeCommand(VolumeAction.DOWN, reply = "Volume down.")

            // Media playback controls (English + Hinglish)
            clean == "play pause" || clean == "play/pause" || clean.contains("toggle playback") ->
                ParsedCommand.MediaCommand(MediaAction.PLAY_PAUSE, "Toggling playback.")
            clean == "pause" || clean == "ruko" || clean == "ruk jao" || clean == "roko" ||
                clean.contains("pause video") || clean.contains("pause music") || clean.contains("pause playback") ->
                ParsedCommand.MediaCommand(MediaAction.PAUSE, "Paused.")
            clean == "resume" || clean == "play" || clean == "chalu karo" ||
                clean.contains("resume video") || clean.contains("resume music") ->
                ParsedCommand.MediaCommand(MediaAction.PLAY, "Resuming playback.")
            clean == "stop" || clean == "band karo" || clean.contains("stop playback") ||
                clean.contains("stop video") || clean.contains("stop music") ->
                ParsedCommand.MediaCommand(MediaAction.STOP, "Playback stopped.")
            clean.contains("next") || clean.contains("skip") || clean.contains("agla") ->
                ParsedCommand.MediaCommand(MediaAction.NEXT, "Skipping to next.")
            clean.contains("previous") || clean == "prev" || clean.contains("pichla") ->
                ParsedCommand.MediaCommand(MediaAction.PREVIOUS, "Playing previous.")
            clean.contains("rewind") || clean.contains("go back 10") ->
                ParsedCommand.MediaCommand(MediaAction.REWIND, "Rewinding.")
            clean.contains("fast forward") || clean.contains("forward") ->
                ParsedCommand.MediaCommand(MediaAction.FAST_FORWARD, "Fast forwarding.")

            // Navigation keys (English + Hinglish)
            clean.contains("go home") || clean == "home" || clean.contains("home screen") ||
                clean.contains("home jao") || clean.contains("ghar jao") ||
                clean.contains("wake tv") || clean.contains("wake screen") || clean.contains("exit screen saver") ->
                ParsedCommand.KeyAction(KEY_HOME, "Home", "Going home.")
            clean.contains("go back") || clean == "back" || clean.contains("piche jao") || clean.contains("wapas jao") ->
                ParsedCommand.KeyAction(KEY_BACK, "Back", "Going back.")
            clean.contains("open settings") || clean == "settings" || clean.contains("settings kholo") ->
                ParsedCommand.KeyAction(KEY_SETTINGS, "Settings", "Opening TV settings.")
            clean == "menu" || clean.contains("open menu") ->
                ParsedCommand.KeyAction(KEY_MENU, "Menu", "Opening menu.")
            clean == "up" || clean == "scroll up" || clean == "move up" || clean == "upar" ->
                ParsedCommand.KeyAction(KEY_DPAD_UP, "Up", "Up.")
            clean == "down" || clean == "scroll down" || clean == "move down" || clean == "neeche" || clean == "niche" ->
                ParsedCommand.KeyAction(KEY_DPAD_DOWN, "Down", "Down.")
            clean == "left" || clean == "move left" || clean == "baaye" ->
                ParsedCommand.KeyAction(KEY_DPAD_LEFT, "Left", "Left.")
            clean == "right" || clean == "move right" || clean == "daaye" ->
                ParsedCommand.KeyAction(KEY_DPAD_RIGHT, "Right", "Right.")
            clean == "ok" || clean == "select" || clean == "enter" || clean == "click" || clean == "okay" ->
                ParsedCommand.KeyAction(KEY_DPAD_CENTER, "Select", "Selected.")
            clean.contains("channel up") || clean.contains("next channel") || clean.contains("agla channel") ->
                ParsedCommand.KeyAction(KEY_CHANNEL_UP, "Channel +", "Channel up.")
            clean.contains("channel down") || clean.contains("previous channel") || clean.contains("pichla channel") ->
                ParsedCommand.KeyAction(KEY_CHANNEL_DOWN, "Channel −", "Channel down.")
            clean.contains("turn off tv") || clean == "power off" || clean.contains("sleep tv") ||
                clean.contains("tv band") || clean.contains("tv off") ->
                ParsedCommand.KeyAction(KEY_TV_POWER, "Power", "Sending TV power command.")

            // Music / video play shortcut
            clean.startsWith("play ") -> {
                val query = clean.removePrefix("play ").trim()
                val encoded = URLEncoder.encode(query, "UTF-8")
                ParsedCommand.LaunchUrl(
                    url = "https://music.youtube.com/search?q=$encoded",
                    reply = "Playing $query on YouTube Music."
                )
            }

            // Website launch
            clean.contains("open browser") || clean.contains("open website") -> {
                val url = Regex("(?i)(?:https?://)?(?:www\\.)?[a-z0-9-]+\\.[a-z]{2,}(?:/[^\\s]*)?")
                    .find(clean)?.value
                if (url != null) {
                    val normalized = if (url.startsWith("http")) url else "https://$url"
                    ParsedCommand.LaunchUrl(normalized, "Opening $url.")
                } else {
                    ParsedCommand.AssistantReply("Please say the website address after open website.")
                }
            }

            // Search query
            clean.startsWith("search for ") || clean.startsWith("search ") || clean.startsWith("google ") -> {
                val query = clean
                    .removePrefix("search for ")
                    .removePrefix("search ")
                    .removePrefix("google ")
                    .trim()
                if (query.isNotEmpty()) {
                    val encoded = URLEncoder.encode(query, "UTF-8")
                    ParsedCommand.LaunchUrl("https://www.google.com/search?q=$encoded", "Searching for $query on TV.")
                } else {
                    ParsedCommand.AssistantReply("What would you like me to search for?")
                }
            }

            // Typing text
            clean.startsWith("type ") -> {
                val text = clean.removePrefix("type ").trim()
                if (text.isNotEmpty()) ParsedCommand.TypeText(text, "Typing $text on TV.")
                else ParsedCommand.AssistantReply("What would you like me to type?")
            }

            // App launch (known or arbitrary TV app)
            clean.startsWith("open ") || clean.startsWith("launch ") || clean.startsWith("start ") -> {
                val target = clean
                    .removePrefix("open ")
                    .removePrefix("launch ")
                    .removePrefix("start ")
                    .removeSuffix(" app")
                    .trim()
                val fallback = knownAppUrls.entries.firstOrNull { (k, _) ->
                    target == k || target.contains(k)
                }?.value
                ParsedCommand.LaunchApp(
                    appQuery = target,
                    fallbackUrl = fallback,
                    reply = "Opening ${target.replaceFirstChar { it.uppercase() }}."
                )
            }

            // Bare known app name in Push-to-Talk (e.g. user just says "YouTube" or "Netflix")
            knownAppUrls.containsKey(clean) -> {
                ParsedCommand.LaunchApp(
                    appQuery = clean,
                    fallbackUrl = knownAppUrls[clean],
                    reply = "Opening ${clean.replaceFirstChar { it.uppercase() }}."
                )
            }

            else -> ParsedCommand.Unknown(command)
        }
    }
}
