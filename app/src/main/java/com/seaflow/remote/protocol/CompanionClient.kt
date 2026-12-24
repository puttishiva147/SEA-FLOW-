package com.seaflow.remote.protocol

import android.content.Context
import com.seaflow.shared.protocol.AssistantState
import com.seaflow.shared.protocol.AudioEffectsStatus
import com.seaflow.shared.protocol.AudioPacket
import com.seaflow.shared.protocol.CompanionConstants
import com.seaflow.shared.protocol.CompanionIdentity
import com.seaflow.shared.protocol.CompanionMessage
import com.seaflow.shared.protocol.CompanionPairingProtocol
import com.seaflow.shared.protocol.CompanionPeerStore
import com.seaflow.shared.protocol.CompanionWire
import com.seaflow.shared.protocol.MediaAction
import com.seaflow.shared.protocol.MicSource
import com.seaflow.shared.protocol.PairedPeer
import com.seaflow.shared.protocol.PairingQrPayload
import com.seaflow.shared.protocol.ReconnectBackoff
import com.seaflow.shared.protocol.SeaflowMood
import com.seaflow.shared.protocol.SingleAliasX509KeyManager
import com.seaflow.shared.protocol.TtsAudioChunk
import com.seaflow.shared.protocol.TvAppInfo
import com.seaflow.shared.protocol.TvCapabilities
import com.seaflow.shared.protocol.VolumeAction
import com.seaflow.shared.voice.WavStreamHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.EOFException
import java.net.InetSocketAddress
import java.security.cert.X509Certificate
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLSocket

data class CompanionConnectionState(
    val connected: Boolean = false,
    val connecting: Boolean = false,
    val peerName: String = "",
    val peerDeviceId: String = "",
    val host: String = "",
    val port: Int = CompanionConstants.DEFAULT_PORT,
    val status: String = "Disconnected",
    val lastActionStatus: String = "",
    val lastActionOk: Boolean = true,
    val lastActionPending: Boolean = false,
    val lastActionAtMs: Long = 0L,
    val pingMs: Long? = null,
    val installedApps: List<TvAppInfo> = emptyList(),
    val capabilities: TvCapabilities = TvCapabilities(),
    val tvMicAvailable: Boolean = false,
    val tvMicMuted: Boolean = false,
    val activeMic: MicSource = MicSource.PHONE,
    val tvEffects: AudioEffectsStatus = AudioEffectsStatus(),
    val accessibilityEnabled: Boolean = false
)

/**
 * Persistent mutual-TLS client connecting SEA FLOW Mobile to SEA FLOW TV (:6470).
 *
 * Key guarantees:
 * - Pairing persists in CompanionPeerStore across app close/reopen/home-screen/TV restarts.
 * - Never rejects QR codes due to phone-vs-TV clock skew (TV is authoritative with monotonic TTL).
 * - Never lies about connection state or command success (real cmdId acknowledgement from TV).
 * - Bounded exponential backoff auto-reconnect + explicit Disconnect, Reconnect, and Forget TV.
 */
class CompanionClient(context: Context) : AutoCloseable {
    private val appContext = context.applicationContext
    val identity = CompanionIdentity(appContext, alias = "seaflow-phone-identity")
    val peerStore = CompanionPeerStore(appContext, prefsName = "seaflow_phone_peers")
    private val sessionPrefs = appContext.getSharedPreferences("seaflow_session_meta", Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(CompanionConnectionState())
    val state: StateFlow<CompanionConnectionState> = _state.asStateFlow()

    private val writeLock = Any()
    private val cmdSeq = AtomicInteger(1)
    private val sendExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "seaflow-companion-send").apply { isDaemon = true }
    }
    private val scheduler = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "seaflow-companion-timer").apply { isDaemon = true }
    }
    private val backoff = ReconnectBackoff()
    private val wantsConnected = AtomicBoolean(false)
    private val active = AtomicBoolean(false)

    @Volatile private var socket: SSLSocket? = null
    @Volatile private var currentPeer: PairedPeer? = null
    @Volatile private var heartbeatTask: ScheduledFuture<*>? = null
    @Volatile private var reconnectTask: ScheduledFuture<*>? = null
    @Volatile var onTvAudioPacket: ((AudioPacket) -> Unit)? = null

    fun lastConnectedPeer(): PairedPeer? {
        val id = sessionPrefs.getString(KEY_LAST_PEER_ID, null)
        val peers = peerStore.listPeers()
        return peers.firstOrNull { it.deviceId == id } ?: peers.firstOrNull()
    }

    /** Updates saved TV IP when mDNS discovers the same TV at a new DHCP address. */
    fun updateDiscoveredPeerEndpoint(deviceId: String?, fingerprintPrefix: String?, host: String, port: Int) {
        val peers = peerStore.listPeers()
        val match = peers.firstOrNull { peer ->
            (!deviceId.isNullOrBlank() && peer.deviceId == deviceId) ||
                (!fingerprintPrefix.isNullOrBlank() &&
                    CompanionPairingProtocol.matchesFingerprintPrefix(peer.fingerprintSha256, fingerprintPrefix))
        } ?: return
        if (match.lastHost != host || match.lastPort != port) {
            peerStore.updateEndpoint(match.fingerprintSha256, host, port)
            val updated = match.copy(lastHost = host, lastPort = port)
            if (currentPeer?.deviceId == updated.deviceId) {
                currentPeer = updated
                if (wantsConnected.get() && !isConnected()) {
                    connectPinned(updated)
                }
            }
        }
    }

    inner class PairingHandle(
        private val pairSocket: SSLSocket,
        val tvDeviceId: String,
        val tvDeviceName: String,
        val tvFingerprint: String,
        val host: String,
        val port: Int,
        val verificationCode: String
    ) : AutoCloseable {
        fun confirm(): PairedPeer {
            CompanionWire.writeControl(
                pairSocket.outputStream,
                CompanionMessage.of(CompanionConstants.MessageType.PAIR_CONFIRM).toJsonString()
            )
            val resultFrame = CompanionWire.readFrame(pairSocket.inputStream)
            val result = CompanionMessage.parse(String(resultFrame.payload, Charsets.UTF_8))
            val accepted = result.payload.optBoolean("accepted", false)
            if (!accepted) {
                val reason = result.payload.optString("reason", "TV rejected pairing request.")
                throw IllegalStateException(reason)
            }
            val peer = PairedPeer(
                deviceId = tvDeviceId,
                deviceName = tvDeviceName,
                fingerprintSha256 = tvFingerprint,
                lastHost = host,
                lastPort = port,
                pairedAtMs = System.currentTimeMillis()
            )
            peerStore.savePeer(peer)
            sessionPrefs.edit().putString(KEY_LAST_PEER_ID, peer.deviceId).apply()
            close()
            return peer
        }

        fun cancel() {
            runCatching {
                CompanionWire.writeControl(
                    pairSocket.outputStream,
                    CompanionMessage.of(CompanionConstants.MessageType.PAIR_REJECT).toJsonString()
                )
            }
            close()
        }

        override fun close() {
            runCatching { pairSocket.close() }
        }
    }

    /** Starts a secure pairing exchange; TV is the authoritative clock for QR expiry. */
    fun beginPairing(
        host: String,
        port: Int = CompanionConstants.DEFAULT_PORT,
        qrPayload: PairingQrPayload? = null
    ): PairingHandle {
        val capturedCert = AtomicReference<X509Certificate?>()
        val ssl = identity.createPairingSslContext(
            capturedPeerCertificate = capturedCert,
            expectedFingerprintPrefix = qrPayload?.fingerprintPrefix
        )
        val s = ssl.socketFactory.createSocket() as SSLSocket
        try {
            s.connect(InetSocketAddress(host.trim(), port), CompanionConstants.CONNECT_TIMEOUT_MS)
            s.soTimeout = CompanionConstants.PAIRING_SOCKET_TIMEOUT_MS
            SingleAliasX509KeyManager.configureCompatibleTls(s)
            s.startHandshake()

            val serverCert = capturedCert.get()
                ?: throw IllegalStateException("TV did not present a TLS certificate.")
            val tvFp = CompanionPairingProtocol.certificateFingerprint(serverCert).lowercase()

            val req = CompanionMessage.of(CompanionConstants.MessageType.PAIR_REQUEST) {
                put("deviceId", identity.deviceId)
                put("deviceName", identity.deviceName)
                put("nonce", qrPayload?.nonce.orEmpty())
                put("manual", qrPayload == null)
            }
            CompanionWire.writeControl(s.outputStream, req.toJsonString())

            val respFrame = CompanionWire.readFrame(s.inputStream)
            val resp = CompanionMessage.parse(String(respFrame.payload, Charsets.UTF_8))
            if (resp.type == CompanionConstants.MessageType.PAIR_RESULT) {
                throw IllegalStateException(resp.payload.optString("reason", "TV rejected pairing."))
            }
            if (resp.type != CompanionConstants.MessageType.PAIR_CHALLENGE) {
                throw IllegalStateException("Unexpected pairing response: ${resp.type}")
            }

            val tvDeviceId = resp.payload.getString("tvDeviceId")
            val tvDeviceName = resp.payload.optString("tvDeviceName", qrPayload?.deviceName ?: "SEA FLOW TV")
            val activeNonce = resp.payload.getString("nonce")
            if (qrPayload != null && !CompanionPairingProtocol.constantTimeEquals(activeNonce, qrPayload.nonce)) {
                throw SecurityException("QR session mismatch. Refresh the QR code on your TV and scan again.")
            }
            val expectedSas = CompanionPairingProtocol.deriveVerificationCode(
                protocolVersion = CompanionConstants.PROTOCOL_VERSION,
                nonceHex = activeNonce,
                tvFingerprintHex = tvFp,
                phoneFingerprintHex = identity.fingerprintSha256,
                tvDeviceId = tvDeviceId,
                phoneDeviceId = identity.deviceId
            )
            return PairingHandle(s, tvDeviceId, tvDeviceName, tvFp, host.trim(), port, expectedSas)
        } catch (error: Exception) {
            runCatching { s.close() }
            val detail = error.localizedMessage?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName
            throw IllegalStateException("Pairing failed ($detail)", error)
        }
    }

    fun connectPinned(peer: PairedPeer) {
        currentPeer = peer
        sessionPrefs.edit().putString(KEY_LAST_PEER_ID, peer.deviceId).apply()
        wantsConnected.set(true)
        backoff.reset()
        cancelReconnect()
        sendExecutor.execute { openPinnedSocket(peer) }
    }

    fun reconnectNow() {
        val peer = currentPeer ?: lastConnectedPeer() ?: return
        connectPinned(peer)
    }

    private fun openPinnedSocket(peer: PairedPeer) {
        if (!wantsConnected.get()) return
        closeSocketOnly()
        _state.update {
            it.copy(
                connecting = true,
                connected = false,
                peerName = peer.deviceName,
                peerDeviceId = peer.deviceId,
                host = peer.lastHost,
                port = peer.lastPort,
                pingMs = null,
                status = "Connecting to ${peer.deviceName} (${peer.lastHost})…"
            )
        }
        val capturedFp = AtomicReference<String?>()
        val ssl = identity.createPinnedSslContext(capturedFp) { fp ->
            CompanionPairingProtocol.constantTimeEquals(fp.lowercase(), peer.fingerprintSha256.lowercase())
        }
        val s = ssl.socketFactory.createSocket() as SSLSocket
        try {
            s.connect(InetSocketAddress(peer.lastHost, peer.lastPort), CompanionConstants.CONNECT_TIMEOUT_MS)
            s.soTimeout = CompanionConstants.HEARTBEAT_TIMEOUT_MS.toInt()
            SingleAliasX509KeyManager.configureCompatibleTls(s)
            s.startHandshake()

            socket = s
            active.set(true)
            backoff.reset()
            _state.update {
                it.copy(
                    connected = true,
                    connecting = false,
                    status = "Connected to ${peer.deviceName}"
                )
            }
            sendControlNow(
                CompanionMessage.of(CompanionConstants.MessageType.HELLO) {
                    put("deviceId", identity.deviceId)
                    put("deviceName", identity.deviceName)
                }
            )
            startHeartbeat()
            Thread({ readLoop(s, peer) }, "seaflow-companion-reader").apply {
                isDaemon = true
                start()
            }
        } catch (error: Exception) {
            runCatching { s.close() }
            active.set(false)
            val msg = error.localizedMessage.orEmpty()
            val fatalCertError = (error is SecurityException || error is IllegalArgumentException) ||
                (error is SSLHandshakeException && (
                    msg.contains("not paired", ignoreCase = true) ||
                        msg.contains("revoked", ignoreCase = true) ||
                        msg.contains("certificate", ignoreCase = true)
                    ))
            if (fatalCertError) {
                wantsConnected.set(false)
                cancelReconnect()
                _state.update {
                    it.copy(
                        connected = false,
                        connecting = false,
                        pingMs = null,
                        status = "Pairing certificate changed — Forget TV & scan QR again"
                    )
                }
            } else {
                val reason = msg.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName
                _state.update {
                    it.copy(
                        connected = false,
                        connecting = false,
                        pingMs = null,
                        status = "TV unreachable ($reason). Retrying…"
                    )
                }
                scheduleReconnect(peer)
            }
        }
    }

    private fun readLoop(s: SSLSocket, peer: PairedPeer) {
        try {
            while (active.get() && !s.isClosed) {
                val frame = CompanionWire.readFrame(s.inputStream)
                when (frame.type) {
                    CompanionConstants.FRAME_CONTROL -> {
                        val msg = CompanionMessage.parse(String(frame.payload, Charsets.UTF_8))
                        handleMessage(msg, peer)
                    }
                    CompanionConstants.FRAME_MIC_AUDIO -> {
                        val packet = AudioPacket.decode(frame.payload)
                        onTvAudioPacket?.invoke(packet)
                    }
                }
            }
        } catch (_: EOFException) {
            // TV closed connection (e.g., app restarted)
        } catch (error: Exception) {
            if (active.get()) {
                _state.update { it.copy(status = "Connection lost: ${error.localizedMessage ?: "reconnecting"}") }
            }
        } finally {
            if (socket === s) {
                active.set(false)
                stopHeartbeat()
                _state.update {
                    it.copy(
                        connected = false,
                        connecting = false,
                        pingMs = null,
                        status = if (wantsConnected.get()) "Disconnected — retrying automatically…" else "Disconnected"
                    )
                }
                if (wantsConnected.get()) scheduleReconnect(peer)
            }
            runCatching { s.close() }
        }
    }

    private fun handleMessage(msg: CompanionMessage, peer: PairedPeer) {
        val p = msg.payload
        when (msg.type) {
            CompanionConstants.MessageType.REVOKE -> {
                wantsConnected.set(false)
                peerStore.revokePeer(peer.deviceId)
                closeSocketOnly()
                _state.update {
                    it.copy(
                        connected = false,
                        connecting = false,
                        pingMs = null,
                        status = "Pairing was revoked on the TV."
                    )
                }
            }
            CompanionConstants.MessageType.DEVICE_INFO -> {
                val caps = TvCapabilities.fromJson(p.optJSONObject("capabilities"))
                _state.update {
                    it.copy(
                        accessibilityEnabled = p.optBoolean("accessibilityEnabled", caps.accessibilityEnabled),
                        tvMicAvailable = p.optBoolean("tvMicAvailable", caps.micPermission),
                        capabilities = caps
                    )
                }
            }
            CompanionConstants.MessageType.APP_LIST -> {
                _state.update { it.copy(installedApps = CompanionMessage.parseAppList(p)) }
            }
            CompanionConstants.MessageType.ACTION_STATUS -> {
                val detail = p.optString("detail", "")
                val ok = p.optBoolean("ok", false)
                _state.update {
                    it.copy(
                        lastActionStatus = detail,
                        lastActionOk = ok,
                        lastActionPending = false,
                        lastActionAtMs = System.currentTimeMillis()
                    )
                }
            }
            CompanionConstants.MessageType.MIC_STATUS -> {
                _state.update {
                    it.copy(
                        activeMic = MicSource.fromString(p.optString("activeMic")),
                        tvMicMuted = p.optBoolean("muted", false),
                        tvMicAvailable = p.optBoolean("tvMicAvailable", false),
                        tvEffects = AudioEffectsStatus.fromJson(p.optJSONObject("tvEffects"))
                    )
                }
            }
            CompanionConstants.MessageType.PONG -> {
                val echoTs = p.optLong("echoTs", 0L)
                if (echoTs > 0L) {
                    val rtt = (System.currentTimeMillis() - echoTs).coerceIn(0L, 60_000L)
                    _state.update { it.copy(pingMs = rtt) }
                }
            }
        }
    }

    fun isConnected(): Boolean = active.get() && socket?.isClosed == false

    private fun sendCommand(type: String, label: String, builder: org.json.JSONObject.() -> Unit) {
        if (!isConnected()) {
            _state.update {
                it.copy(
                    lastActionStatus = "TV offline — cannot send $label",
                    lastActionOk = false,
                    lastActionPending = false,
                    lastActionAtMs = System.currentTimeMillis()
                )
            }
            return
        }
        val cmdId = cmdSeq.getAndIncrement()
        _state.update {
            it.copy(
                lastActionStatus = "Sending $label…",
                lastActionPending = true,
                lastActionAtMs = System.currentTimeMillis()
            )
        }
        sendControl(
            CompanionMessage.of(type) {
                put("cmdId", cmdId)
                builder()
            }
        )
    }

    fun pressKey(keyCode: Int, label: String = "Key") =
        sendCommand(CompanionConstants.MessageType.CMD_KEY, label) { put("keyCode", keyCode) }

    fun launchApp(appQueryOrPackage: String, fallbackUrl: String? = null) =
        sendCommand(CompanionConstants.MessageType.CMD_LAUNCH_APP, appQueryOrPackage) {
            put("app", appQueryOrPackage)
            if (!fallbackUrl.isNullOrBlank()) put("fallbackUrl", fallbackUrl)
        }

    fun launchUrl(url: String) =
        sendCommand(CompanionConstants.MessageType.CMD_LAUNCH_URL, "URL") { put("url", url) }

    fun searchOnTv(query: String) =
        sendCommand(CompanionConstants.MessageType.CMD_SEARCH, "Search") { put("query", query) }

    fun mediaAction(action: MediaAction) =
        sendCommand(CompanionConstants.MessageType.CMD_MEDIA, action.name.replace('_', ' ')) {
            put("action", action.name)
        }

    fun volumeAction(action: VolumeAction, levelPercent: Int? = null) =
        sendCommand(CompanionConstants.MessageType.CMD_VOLUME, "Volume ${action.name}") {
            put("action", action.name)
            if (levelPercent != null) put("level", levelPercent)
        }

    fun sendText(text: String) =
        sendCommand(CompanionConstants.MessageType.CMD_TEXT, "Text input") { put("text", text) }

    fun refreshAppList() = sendControl(CompanionMessage.of(CompanionConstants.MessageType.CMD_LIST_APPS))

    fun selectMic(source: MicSource, muted: Boolean = source == MicSource.MUTED) =
        sendControl(CompanionMessage.of(CompanionConstants.MessageType.MIC_SELECT) {
            put("source", source.name)
            put("muted", muted)
        })

    fun syncAssistantState(state: AssistantState) = sendControl(
        CompanionMessage.of(CompanionConstants.MessageType.ASSISTANT_STATE) { put("state", state.name) }
    )

    fun syncPartialTranscript(text: String) = sendControl(
        CompanionMessage.of(CompanionConstants.MessageType.TRANSCRIPT_PARTIAL) { put("text", text) }
    )

    fun syncFinalTranscript(text: String) = sendControl(
        CompanionMessage.of(CompanionConstants.MessageType.TRANSCRIPT_FINAL) { put("text", text) }
    )

    fun syncAssistantText(text: String, speakLocallyOnTv: Boolean = false) = sendControl(
        CompanionMessage.of(CompanionConstants.MessageType.ASSISTANT_TEXT) {
            put("text", text)
            put("speakLocally", speakLocallyOnTv)
        }
    )

    fun syncMood(mood: SeaflowMood, caption: String, confidence: Float) = sendControl(
        CompanionMessage.of(CompanionConstants.MessageType.MOOD_UPDATE) {
            put("mood", mood.name)
            put("caption", caption)
            put("confidence", confidence.toDouble())
        }
    )

    fun syncAudioLevel(level: Float) = sendControl(
        CompanionMessage.of(CompanionConstants.MessageType.AUDIO_LEVEL) {
            put("level", level.coerceIn(0f, 1f).toDouble())
        }
    )

    fun streamTtsWav(wavBytes: ByteArray) {
        if (!isConnected()) return
        val info = WavStreamHelper.parseHeader(wavBytes) ?: return
        sendExecutor.execute {
            runCatching {
                sendControlNow(
                    CompanionMessage.of(CompanionConstants.MessageType.TTS_AUDIO_START) {
                        put("sampleRate", info.sampleRateHz)
                        put("channels", info.channels)
                    }
                )
                val idHash = wavBytes.contentHashCode()
                val chunkSize = 8192
                var offset = info.dataOffset
                val end = (info.dataOffset + info.dataSize).coerceAtMost(wavBytes.size)
                var seq = 0
                while (offset < end && isConnected()) {
                    val len = minOf(chunkSize, end - offset)
                    val slice = wavBytes.copyOfRange(offset, offset + len)
                    synchronized(writeLock) {
                        socket?.let { CompanionWire.writeTtsChunk(it.outputStream, TtsAudioChunk(idHash, seq++, slice)) }
                    }
                    offset += len
                }
                sendControlNow(CompanionMessage.of(CompanionConstants.MessageType.TTS_AUDIO_END))
            }
        }
    }

    fun revokePeer(deviceId: String) {
        val peer = peerStore.listPeers().firstOrNull { it.deviceId == deviceId }
        if (currentPeer?.deviceId == deviceId && isConnected()) {
            sendControl(CompanionMessage.of(CompanionConstants.MessageType.REVOKE))
            wantsConnected.set(false)
            closeSocketOnly()
        }
        peerStore.revokePeer(deviceId)
        if (sessionPrefs.getString(KEY_LAST_PEER_ID, null) == deviceId) {
            sessionPrefs.edit().remove(KEY_LAST_PEER_ID).apply()
        }
        if (peer != null && currentPeer?.deviceId == peer.deviceId) {
            currentPeer = null
            _state.update {
                it.copy(
                    connected = false,
                    connecting = false,
                    pingMs = null,
                    installedApps = emptyList(),
                    capabilities = TvCapabilities(),
                    status = "Removed ${peer.deviceName}"
                )
            }
        }
    }

    private fun sendControl(message: CompanionMessage) {
        if (!isConnected()) return
        sendExecutor.execute { runCatching { sendControlNow(message) } }
    }

    private fun sendControlNow(message: CompanionMessage) {
        synchronized(writeLock) {
            val s = socket ?: return
            if (s.isClosed) return
            CompanionWire.writeControl(s.outputStream, message.toJsonString())
        }
    }

    fun sendPingNow() {
        sendControl(CompanionMessage.of(CompanionConstants.MessageType.PING) {
            put("ts", System.currentTimeMillis())
        })
    }

    private fun startHeartbeat() {
        stopHeartbeat()
        heartbeatTask = scheduler.scheduleAtFixedRate({
            if (isConnected()) sendPingNow()
        }, 1_000L, CompanionConstants.HEARTBEAT_INTERVAL_MS, TimeUnit.MILLISECONDS)
    }

    private fun stopHeartbeat() {
        heartbeatTask?.cancel(false)
        heartbeatTask = null
    }

    private fun scheduleReconnect(peer: PairedPeer) {
        if (!wantsConnected.get()) return
        cancelReconnect()
        val delayMs = backoff.nextDelayMs()
        reconnectTask = scheduler.schedule({
            if (wantsConnected.get()) {
                sendExecutor.execute { openPinnedSocket(peer) }
            }
        }, delayMs, TimeUnit.MILLISECONDS)
    }

    private fun cancelReconnect() {
        reconnectTask?.cancel(false)
        reconnectTask = null
    }

    private fun closeSocketOnly() {
        stopHeartbeat()
        active.set(false)
        runCatching { socket?.close() }
        socket = null
    }

    fun disconnect() {
        wantsConnected.set(false)
        cancelReconnect()
        runCatching {
            if (isConnected()) sendControlNow(CompanionMessage.of(CompanionConstants.MessageType.SESSION_CLOSE))
        }
        closeSocketOnly()
        _state.update { it.copy(connected = false, connecting = false, pingMs = null, status = "Disconnected") }
    }

    override fun close() {
        disconnect()
        scheduler.shutdownNow()
        sendExecutor.shutdownNow()
    }

    companion object {
        private const val KEY_LAST_PEER_ID = "last_companion_peer_id"
    }
}
