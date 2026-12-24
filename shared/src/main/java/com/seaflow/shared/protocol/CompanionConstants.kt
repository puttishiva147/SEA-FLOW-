package com.seaflow.shared.protocol

/** Shared protocol constants for SEA FLOW Phone <-> TV companion communication. */
object CompanionConstants {
    const val PROTOCOL_VERSION = 1
    const val MDNS_SERVICE_TYPE = "_seaflow._tcp."
    const val ANDROID_TV_REMOTE_MDNS_TYPE = "_androidtvremote2._tcp."
    const val DEFAULT_PORT = 6470
    const val QR_SCHEME = "seaflow"
    const val QR_HOST = "pair"

    const val PAIRING_EXPIRY_MS = 5 * 60 * 1000L // 5 minutes
    const val PAIRING_EXPIRY_SECONDS = 300L
    const val MIN_NONCE_BYTES = 16 // 128 bits
    const val MAX_CONTROL_FRAME_BYTES = 64 * 1024
    const val MAX_AUDIO_FRAME_BYTES = 16 * 1024
    const val MAX_TTS_FRAME_BYTES = 32 * 1024
    const val HEARTBEAT_INTERVAL_MS = 6_000L
    const val HEARTBEAT_TIMEOUT_MS = 20_000L
    const val CONNECT_TIMEOUT_MS = 8_000
    const val PAIRING_SOCKET_TIMEOUT_MS = 90_000
    const val MAX_CONSUMED_NONCES = 128
    const val PAIRING_RATE_LIMIT_MS = 500L
    const val MIN_RECONNECT_MS = 1_000L
    const val MAX_RECONNECT_MS = 25_000L

    // Wire frame types
    const val FRAME_CONTROL: Byte = 0x01
    const val FRAME_MIC_AUDIO: Byte = 0x02
    const val FRAME_TTS_AUDIO: Byte = 0x03

    // Audio source ids for binary audio packets
    const val AUDIO_SOURCE_PHONE: Byte = 1
    const val AUDIO_SOURCE_TV: Byte = 2

    // Control message types
    object MessageType {
        const val PAIR_REQUEST = "PAIR_REQUEST"
        const val PAIR_CHALLENGE = "PAIR_CHALLENGE"
        const val PAIR_CONFIRM = "PAIR_CONFIRM"
        const val PAIR_REJECT = "PAIR_REJECT"
        const val PAIR_RESULT = "PAIR_RESULT"

        const val HELLO = "HELLO"
        const val PING = "PING"
        const val PONG = "PONG"
        const val SESSION_CLOSE = "SESSION_CLOSE"
        const val REVOKE = "REVOKE"

        const val ASSISTANT_STATE = "ASSISTANT_STATE"
        const val TRANSCRIPT_PARTIAL = "TRANSCRIPT_PARTIAL"
        const val TRANSCRIPT_FINAL = "TRANSCRIPT_FINAL"
        const val ASSISTANT_TEXT = "ASSISTANT_TEXT"
        const val MOOD_UPDATE = "MOOD_UPDATE"
        const val AUDIO_LEVEL = "AUDIO_LEVEL"

        const val CMD_KEY = "CMD_KEY"
        const val CMD_LAUNCH_APP = "CMD_LAUNCH_APP"
        const val CMD_LAUNCH_URL = "CMD_LAUNCH_URL"
        const val CMD_MEDIA = "CMD_MEDIA"
        const val CMD_VOLUME = "CMD_VOLUME"
        const val CMD_TEXT = "CMD_TEXT"
        const val CMD_SEARCH = "CMD_SEARCH"
        const val CMD_LIST_APPS = "CMD_LIST_APPS"

        const val ACTION_STATUS = "ACTION_STATUS"
        const val APP_LIST = "APP_LIST"
        const val DEVICE_INFO = "DEVICE_INFO"

        const val MIC_SELECT = "MIC_SELECT"
        const val MIC_STATUS = "MIC_STATUS"

        const val TTS_AUDIO_START = "TTS_AUDIO_START"
        const val TTS_AUDIO_END = "TTS_AUDIO_END"
    }
}
