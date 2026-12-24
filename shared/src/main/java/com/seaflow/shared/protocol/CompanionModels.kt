package com.seaflow.shared.protocol

import org.json.JSONArray
import org.json.JSONObject

/** Synchronized assistant lifecycle states shared across SEA FLOW Phone and TV. */
enum class AssistantState {
    STANDBY,
    WAKE,
    LISTENING,
    PROCESSING,
    SPEAKING,
    ERROR;

    val isActiveOverlayState: Boolean
        get() = this == WAKE || this == LISTENING || this == PROCESSING || this == SPEAKING

    companion object {
        fun fromString(value: String?): AssistantState =
            entries.firstOrNull { it.name.equals(value, ignoreCase = true) } ?: STANDBY
    }
}

/** Cautious estimate of vocal delivery tone; never a claim of true emotion. */
enum class SeaflowMood {
    NEUTRAL,
    HAPPY,
    ENERGETIC,
    FRUSTRATED,
    GENTLE,
    CURIOUS,
    CONCERNED,
    SLEEPY;

    companion object {
        fun fromString(value: String?): SeaflowMood =
            entries.firstOrNull { it.name.equals(value, ignoreCase = true) } ?: NEUTRAL
    }
}

/** Active microphone endpoint selected for the unified assistant. */
enum class MicSource {
    PHONE,
    TV,
    AUTO,
    MUTED;

    companion object {
        fun fromString(value: String?): MicSource =
            entries.firstOrNull { it.name.equals(value, ignoreCase = true) } ?: PHONE
    }
}

enum class MediaAction {
    PLAY,
    PAUSE,
    PLAY_PAUSE,
    STOP,
    NEXT,
    PREVIOUS,
    REWIND,
    FAST_FORWARD;

    companion object {
        fun fromString(value: String?): MediaAction? =
            entries.firstOrNull { it.name.equals(value, ignoreCase = true) }
    }
}

enum class VolumeAction {
    UP,
    DOWN,
    MUTE,
    UNMUTE,
    SET;

    companion object {
        fun fromString(value: String?): VolumeAction? =
            entries.firstOrNull { it.name.equals(value, ignoreCase = true) }
    }
}

data class TvAppInfo(
    val packageName: String,
    val label: String,
    val isLeanback: Boolean = true
) {
    fun toJson(): JSONObject = JSONObject()
        .put("packageName", packageName)
        .put("label", label)
        .put("isLeanback", isLeanback)

    companion object {
        fun fromJson(obj: JSONObject): TvAppInfo = TvAppInfo(
            packageName = obj.getString("packageName"),
            label = obj.optString("label", obj.getString("packageName")),
            isLeanback = obj.optBoolean("isLeanback", true)
        )
    }
}

data class AudioEffectsStatus(
    val noiseSuppressor: Boolean = false,
    val echoCanceler: Boolean = false,
    val automaticGainControl: Boolean = false
) {
    fun toJson(): JSONObject = JSONObject()
        .put("ns", noiseSuppressor)
        .put("aec", echoCanceler)
        .put("agc", automaticGainControl)

    companion object {
        fun fromJson(obj: JSONObject?): AudioEffectsStatus = if (obj == null) {
            AudioEffectsStatus()
        } else {
            AudioEffectsStatus(
                noiseSuppressor = obj.optBoolean("ns", false),
                echoCanceler = obj.optBoolean("aec", false),
                automaticGainControl = obj.optBoolean("agc", false)
            )
        }
    }
}

/** Real runtime capabilities reported by the connected Android TV device. */
data class TvCapabilities(
    val navigation: Boolean = false,
    val back: Boolean = false,
    val home: Boolean = true,
    val volume: Boolean = true,
    val media: Boolean = true,
    val apps: Boolean = true,
    val textInput: Boolean = false,
    val channels: Boolean = false,
    val power: Boolean = false,
    val overlayAllowed: Boolean = false,
    val accessibilityEnabled: Boolean = false,
    val micPermission: Boolean = false
) {
    fun toJson(): JSONObject = JSONObject()
        .put("nav", navigation)
        .put("back", back)
        .put("home", home)
        .put("vol", volume)
        .put("media", media)
        .put("apps", apps)
        .put("text", textInput)
        .put("ch", channels)
        .put("power", power)
        .put("overlay", overlayAllowed)
        .put("a11y", accessibilityEnabled)
        .put("mic", micPermission)

    companion object {
        fun fromJson(obj: JSONObject?): TvCapabilities = if (obj == null) {
            TvCapabilities()
        } else {
            TvCapabilities(
                navigation = obj.optBoolean("nav", false),
                back = obj.optBoolean("back", false),
                home = obj.optBoolean("home", true),
                volume = obj.optBoolean("vol", true),
                media = obj.optBoolean("media", true),
                apps = obj.optBoolean("apps", true),
                textInput = obj.optBoolean("text", false),
                channels = obj.optBoolean("ch", false),
                power = obj.optBoolean("power", false),
                overlayAllowed = obj.optBoolean("overlay", false),
                accessibilityEnabled = obj.optBoolean("a11y", false),
                micPermission = obj.optBoolean("mic", false)
            )
        }
    }
}

data class PairingQrPayload(
    val version: Int = CompanionConstants.PROTOCOL_VERSION,
    val host: String,
    val port: Int = CompanionConstants.DEFAULT_PORT,
    val deviceId: String,
    val deviceName: String,
    val fingerprintPrefix: String,
    val nonce: String,
    val expiresAtEpochSeconds: Long
) {
    fun isExpired(nowEpochSeconds: Long = System.currentTimeMillis() / 1000L): Boolean =
        nowEpochSeconds > expiresAtEpochSeconds
}

data class PairedPeer(
    val deviceId: String,
    val deviceName: String,
    val fingerprintSha256: String,
    val lastHost: String,
    val lastPort: Int = CompanionConstants.DEFAULT_PORT,
    val pairedAtMs: Long = System.currentTimeMillis()
)

data class AssistantSyncSnapshot(
    val state: AssistantState = AssistantState.STANDBY,
    val mood: SeaflowMood = SeaflowMood.NEUTRAL,
    val moodCaption: String = "Ready when you are.",
    val moodConfidence: Float = 0.0f,
    val partialTranscript: String = "",
    val finalTranscript: String = "",
    val assistantText: String = "",
    val lastAction: String = "",
    val audioLevel: Float = 0f,
    val activeMic: MicSource = MicSource.PHONE,
    val micMuted: Boolean = false,
    val tvMicAvailable: Boolean = false,
    val tvEffects: AudioEffectsStatus = AudioEffectsStatus(),
    val phoneEffects: AudioEffectsStatus = AudioEffectsStatus(),
    val updatedAtMs: Long = 0L
)

/**
 * Versioned JSON control message envelope.
 * Rejects unsupported protocol versions and malformed payloads.
 */
data class CompanionMessage(
    val version: Int = CompanionConstants.PROTOCOL_VERSION,
    val type: String,
    val timestampMs: Long = System.currentTimeMillis(),
    val payload: JSONObject = JSONObject()
) {
    fun toJsonString(): String = JSONObject()
        .put("v", version)
        .put("type", type)
        .put("ts", timestampMs)
        .put("payload", payload)
        .toString()

    companion object {
        fun parse(rawJson: String): CompanionMessage {
            require(rawJson.length <= CompanionConstants.MAX_CONTROL_FRAME_BYTES) {
                "Control message exceeds size limit."
            }
            val obj = JSONObject(rawJson)
            require(obj.has("v") && obj.has("type")) {
                "Control message missing mandatory version or type."
            }
            val version = obj.getInt("v")
            require(version == CompanionConstants.PROTOCOL_VERSION) {
                "Unsupported companion protocol version: $version"
            }
            val type = obj.getString("type").trim()
            require(type.isNotEmpty() && type.length <= 48) {
                "Invalid control message type."
            }
            val ts = obj.optLong("ts", System.currentTimeMillis())
            val payload = obj.optJSONObject("payload") ?: JSONObject()
            return CompanionMessage(version, type, ts, payload)
        }

        fun of(type: String, builder: JSONObject.() -> Unit = {}): CompanionMessage {
            val payload = JSONObject().apply(builder)
            return CompanionMessage(
                version = CompanionConstants.PROTOCOL_VERSION,
                type = type,
                timestampMs = System.currentTimeMillis(),
                payload = payload
            )
        }

        fun appListMessage(apps: List<TvAppInfo>): CompanionMessage = of(CompanionConstants.MessageType.APP_LIST) {
            val arr = JSONArray()
            apps.take(120).forEach { arr.put(it.toJson()) }
            put("apps", arr)
        }

        fun parseAppList(payload: JSONObject): List<TvAppInfo> {
            val arr = payload.optJSONArray("apps") ?: return emptyList()
            return buildList {
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    runCatching { TvAppInfo.fromJson(item) }.getOrNull()?.let(::add)
                }
            }
        }
    }
}
