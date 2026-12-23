package com.seaflow.remote

import com.seaflow.remote.protocol.CompanionClient
import com.seaflow.remote.protocol.TvRemoteClient

/** Process-scoped holder allowing UI and VoiceListeningService to share live TV links cleanly. */
internal object CompanionSessionHolder {
    @Volatile
    var companionClient: CompanionClient? = null

    @Volatile
    var atvRemoteClient: TvRemoteClient? = null
}
