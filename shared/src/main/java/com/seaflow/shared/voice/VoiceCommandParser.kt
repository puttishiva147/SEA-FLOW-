package com.seaflow.shared.voice

import com.seaflow.shared.protocol.MediaAction
import com.seaflow.shared.protocol.MicSource
import com.seaflow.shared.protocol.VolumeAction
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Structured intent parsed from a wake-phrase-gated voice command. */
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
 * Extracts commands only when the wake phrase (default "SeaFlow", e.g. "Hey SeaFlow")
 * is spoken as a complete leading word, preventing accidental triggers on substrings.
 */
object VoiceCommandParser {
    const val DEFAULT_WAKE_NAME = "SeaFlow"

    // Android KeyEvent numeric codes (kept as literals so JVM unit tests run cleanly).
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
    const val KEY_SETTINGS = 176
    const val KEY_TV_POWER = 177

    private val knownAppUrls = mapOf(
        "youtube" to "https://www.youtube.com",
        "youtube music" to "https://music.youtube.com",
        "netflix" to "https://www.netflix.com",
        "prime video" to "https://www.primevideo.com",
        "amazon prime" to "https://www.primevideo.com",
        "hotstar" to "https://www.hotstar.com",
        "jiohotstar" to "https://www.hotstar.com",
        "disney plus" to "https://www.hotstar.com",
        "spotify" to "https://open.spotify.com",
        "chatgpt" to "https://chatgpt.com/",
        "chat gpt" to "https://chatgpt.com/",
        "gemini" to "https://gemini.google.com/",
        "google" to "https://www.google.com",
        "play store" to "https://play.google.com/store"
    )

    fun extractCommand(phrase: String, nickname: String = DEFAULT_WAKE_NAME): String? {
        val wakeName = nickname.trim()
        if (wakeName.isEmpty()) return null

        // Also accept "sea flow" (with space) when nickname is "SeaFlow" since ASR frequently splits it.
        val spacedAlt = if (wakeName.equals("SeaFlow", ignoreCase = true)) {
            "(?:seaflow|sea\\s+flow)"
        } else {
            Regex.escape(wakeName)
        }
        val wakePattern = Regex(
            "^(?:(?:hey|hi|okay|ok)\\s+)?$spacedAlt(?=$|[\\s,:])",
            RegexOption.IGNORE_CASE
        )
        val trimmed = phrase.trim()
        val match = wakePattern.find(trimmed) ?: return null
        return trimmed
            .substring(match.range.last + 1)
            .trim()
            .trimStart(',', ':', '.')
            .trim()
            .lowercase(Locale.ROOT)
    }

    fun parse(command: String, nowMs: Long = System.currentTimeMillis()): ParsedCommand {
        val clean = command.trim().lowercase(Locale.ROOT)
        if (clean.isEmpty()) return ParsedCommand.WakeOnly

        return when {
            // Conversational / identity replies
            clean == "hello" || clean == "hi" || clean == "hey" ->
                ParsedCommand.AssistantReply("Hello! I'm SEA FLOW. How can I assist you?")
            clean.contains("who are you") || clean.contains("your name") ->
                ParsedCommand.AssistantReply("I'm SEA FLOW, your connected phone and television voice assistant by Shiva Technologies Group.")
            clean.contains("how are you") ->
                ParsedCommand.AssistantReply("All systems are ready. What would you like on your TV?")
            clean.contains("what time") || clean == "time" -> {
                val time = SimpleDateFormat("h:mm a", Locale("en", "IN")).format(Date(nowMs))
                ParsedCommand.AssistantReply("It is $time.")
            }
            clean.contains("what date") || clean.contains("today's date") || clean == "date" -> {
                val date = SimpleDateFormat("EEEE, d MMMM", Locale("en", "IN")).format(Date(nowMs))
                ParsedCommand.AssistantReply("Today is $date.")
            }
            clean.contains("what can you do") || clean == "help" || clean.contains("help me") ->
                ParsedCommand.AssistantReply(
                    "I can launch TV apps, navigate menus, adjust volume, control playback, search the web, switch between phone and TV microphones, and keep both screens in sync."
                )

            // Microphone selection & mute
            clean.contains("mute mic") || clean.contains("mute microphone") ->
                ParsedCommand.SelectMic(MicSource.MUTED, "Microphone muted.")
            clean.contains("use tv mic") || clean.contains("switch to tv mic") || clean.contains("tv microphone") ->
                ParsedCommand.SelectMic(MicSource.TV, "Switched active microphone to TV.")
            clean.contains("use phone mic") || clean.contains("switch to phone mic") || clean.contains("phone microphone") ->
                ParsedCommand.SelectMic(MicSource.PHONE, "Switched active microphone to Phone.")
            clean.contains("auto mic") || clean.contains("automatic mic") ->
                ParsedCommand.SelectMic(MicSource.AUTO, "Automatic microphone selection enabled.")

            // Volume controls
            clean.contains("unmute") ->
                ParsedCommand.VolumeCommand(VolumeAction.UNMUTE, reply = "TV unmuted.")
            clean.contains("mute") ->
                ParsedCommand.VolumeCommand(VolumeAction.MUTE, reply = "TV muted.")
            Regex("(?:set\\s+)?volume\\s+(?:to\\s+)?(\\d{1,3})").find(clean) != null -> {
                val level = Regex("(?:set\\s+)?volume\\s+(?:to\\s+)?(\\d{1,3})")
                    .find(clean)!!.groupValues[1].toInt().coerceIn(0, 100)
                ParsedCommand.VolumeCommand(VolumeAction.SET, level, "Setting TV volume to $level percent.")
            }
            clean.contains("volume up") || clean.contains("louder") || clean.contains("increase volume") ->
                ParsedCommand.VolumeCommand(VolumeAction.UP, reply = "Volume up.")
            clean.contains("volume down") || clean.contains("quieter") || clean.contains("decrease volume") || clean.contains("lower volume") ->
                ParsedCommand.VolumeCommand(VolumeAction.DOWN, reply = "Volume down.")

            // Media playback controls
            clean == "play pause" || clean == "play/pause" || clean.contains("toggle playback") ->
                ParsedCommand.MediaCommand(MediaAction.PLAY_PAUSE, "Toggling playback.")
            clean == "pause" || clean.contains("pause video") || clean.contains("pause music") || clean.contains("pause playback") ->
                ParsedCommand.MediaCommand(MediaAction.PAUSE, "Paused.")
            clean == "resume" || clean == "play" || clean.contains("resume video") || clean.contains("resume music") ->
                ParsedCommand.MediaCommand(MediaAction.PLAY, "Resuming playback.")
            clean == "stop" || clean.contains("stop playback") || clean.contains("stop video") || clean.contains("stop music") ->
                ParsedCommand.MediaCommand(MediaAction.STOP, "Playback stopped.")
            clean.contains("next") || clean.contains("skip") ->
                ParsedCommand.MediaCommand(MediaAction.NEXT, "Skipping to next.")
            clean.contains("previous") || clean.contains("go to previous") || clean == "prev" ->
                ParsedCommand.MediaCommand(MediaAction.PREVIOUS, "Playing previous.")
            clean.contains("rewind") || clean.contains("go back 10") ->
                ParsedCommand.MediaCommand(MediaAction.REWIND, "Rewinding.")
            clean.contains("fast forward") || clean.contains("forward") ->
                ParsedCommand.MediaCommand(MediaAction.FAST_FORWARD, "Fast forwarding.")

            // Navigation keys
            clean.contains("go home") || clean == "home" || clean.contains("home screen") ||
                clean.contains("wake tv") || clean.contains("wake screen") || clean.contains("exit screen saver") ->
                ParsedCommand.KeyAction(KEY_HOME, "Home", "Going home.")
            clean.contains("go back") || clean == "back" ->
                ParsedCommand.KeyAction(KEY_BACK, "Back", "Going back.")
            clean.contains("open settings") || clean == "settings" ->
                ParsedCommand.KeyAction(KEY_SETTINGS, "Settings", "Opening TV settings.")
            clean == "menu" || clean.contains("open menu") ->
                ParsedCommand.KeyAction(KEY_MENU, "Menu", "Opening menu.")
            clean == "up" || clean == "scroll up" || clean == "move up" ->
                ParsedCommand.KeyAction(KEY_DPAD_UP, "Up", "Up.")
            clean == "down" || clean == "scroll down" || clean == "move down" ->
                ParsedCommand.KeyAction(KEY_DPAD_DOWN, "Down", "Down.")
            clean == "left" || clean == "move left" ->
                ParsedCommand.KeyAction(KEY_DPAD_LEFT, "Left", "Left.")
            clean == "right" || clean == "move right" ->
                ParsedCommand.KeyAction(KEY_DPAD_RIGHT, "Right", "Right.")
            clean == "ok" || clean == "select" || clean == "enter" || clean == "click" ->
                ParsedCommand.KeyAction(KEY_DPAD_CENTER, "Select", "Selected.")
            clean.contains("turn off tv") || clean == "power off" || clean.contains("sleep tv") ->
                ParsedCommand.KeyAction(KEY_TV_POWER, "Power", "Sending TV power command.")

            // Music search / playback shortcut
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

            else -> ParsedCommand.Unknown(command)
        }
    }
}
