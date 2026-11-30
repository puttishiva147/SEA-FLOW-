package com.seaflow.remote

import java.util.Locale

/**
 * Extracts a command only when the configured assistant nickname is spoken
 * as a complete leading word. Supports natural prefixes such as "Hey SeaFlow"
 * and "Okay Nexa" without accidentally triggering on words like "SeaFlowX".
 */
internal object VoiceCommandParser {
    fun extractCommand(phrase: String, nickname: String): String? {
        val wakeName = nickname.trim()
        if (wakeName.isEmpty()) return null

        val wakePattern = Regex(
            "^(?:(?:hey|hi|okay|ok)\\s+)?${Regex.escape(wakeName)}(?=$|[\\s,:])",
            RegexOption.IGNORE_CASE
        )
        val match = wakePattern.find(phrase.trim()) ?: return null
        return phrase.trim()
            .substring(match.range.last + 1)
            .trim()
            .trimStart(',', ':')
            .trim()
            .lowercase(Locale.ROOT)
    }
}
