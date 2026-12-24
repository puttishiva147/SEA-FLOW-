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
import com.seaflow.shared.protocol.TtsAudioChunk
import com.seaflow.shared.protocol.TvAppInfo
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
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLSocket

data class CompanionConnectionState(
    val connected: Boolean = false,
    val connecting: Boolean = false,
    val peerName: String = "",
    val peerDeviceId: String = "",
    val host: String = "",
    val port: Int = CompanionConstants.DEFAULT_PORT,
    val status: String = "Companion disconnected",
    val lastActionStatus: String = "",
    val lastActionOk: Boolean = true,
    val lastActionAtMs: Long = 0L,
    val pingMs: Long? = null,
    val installedApps: List<TvAppInfo> = emptyList(),
    val tvMicAvailable: Boolean = false,
    val tvMicMuted: Boolean = false,
    val activeMic: MicSource = MicSource.PHONE,
    val tvEffects: AudioEffectsStatus = AudioEffectsStatus(),
    val accessibilityEnabled: Boolean = false,
    val tvAudioLevel: Float = 0f
)

/**
 * Mutual-TLS client connecting SEA FLOW Mobile to SEA FLOW TV Companion (:6470).
 * Supports QR/SAS pairing, strict certificate pinning, revocation, heartbeat,
 * bounded exponential reconnect backoff, command execution, assistant state sync,
 * incoming TV microphone audio packets, and outgoing Phone TTS audio relay.
 */
class CompanionClient(context: Context) : AutoCloseable {
    private val appContext = context.applicationContext
    val identity = CompanionIdentity(appContext, alias = "seaflow-phone-identity")
    val peerStore = CompanionPeerStore(appContext, prefsName = "seaflow_phone_peers")

    private val _state = MutableStateFlow(CompanionConnectionState())
    val state: StateFlow<CompanionConnectionState> = _state.asStateFlow()

    private val writeLock = Any()
    private val sendExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "seaflow-companion-send").apply { isDaemon = true }
    }
    private val scheduler = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "seaflow-companion-timer").apply { isDaemon = true }
    }
    private val backoff = ReconnectBackoff()
    private val wantsConnected = AtomicBoolean(false)
    private val active = AtomicBoolean(false)

    @Volatile
    private var socket: SSLSocket? = null

    @Volatile
    private var currentPeer: PairedPeer? = null

    @Volatile
    private var heartbeatTask: ScheduledFuture<*>? = null

    @Volatile
    private var reconnectTask: ScheduledFuture<*>? = null

    @Volatile
    var onTvAudioPacket: ((AudioPacket) -> Unit)? = null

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

    /** Starts a secure QR pairing exchange; caller verifies SAS code and calls confirm() or cancel(). */
    fun beginPairing(
        host: String,
        port: Int = CompanionConstants.DEFAULT_PORT,
        qrPayload: PairingQrPayload? = null
    ): PairingHandle {
        if (qrPayload != null && qrPayload.isExpired()) {
            throw IllegalStateException("This TV QR code expired. Refresh the QR code on your TV.")
        }
        val capturedCert = AtomicReference<X509Certificate?>()
        val ssl = identity.createPairingSslContext(
            capturedPeerCertificate = capturedCert,
            expectedFingerprintPrefix = qrPayload?.fingerprintPrefix
        )
        val s = ssl.socketFactory.createSocket() as SSLSocket
        try {
            s.connect(InetSocketAddress(host.trim(), port), CompanionConstants.CONNECT_TIMEOUT_MS)
            s.soTimeout = CompanionConstants.PAIRING_SOCKET_TIMEOUT_MS
            val supported = s.supportedProtocols.toSet()
            s.enabledProtocols = listOf("TLSv1.3", "TLSv1.2").filter { it in supported }.toTypedArray()
            s.startHandshake()

            val serverCert = capturedCert.get()
                ?: throw IllegalStateException("TV did not present its pairing certificate.")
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
                throw SecurityException("TV pairing nonce mismatch. Possible replay or spoofing.")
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
            throw error
        }
    }

    /** Connects (and auto-reconnects) to a previously paired TV using strict fingerprint pinning. */
    fun connectPinned(peer: PairedPeer) {
        currentPeer = peer
        wantsConnected.set(true)
        backoff.reset()
        cancelReconnect()
        sendExecutor.execute { openPinnedSocket(peer) }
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
                status = "Connecting securely to ${peer.deviceName}…"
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
            val supported = s.supportedProtocols.toSet()
            s.enabledProtocols = listOf("TLSv1.3", "TLSv1.2").filter { it in supported }.toTypedArray()
            s.startHandshake()

            socket = s
            active.set(true)
            backoff.reset()
            _state.update {
                it.copy(
                    connected = true,
                    connecting = false,
                    status = "Connected securely to ${peer.deviceName}"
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
            _state.update {
                it.copy(
                    connected = false,
                    connecting = false,
                    status = "Companion link unavailable: ${error.localizedMessage ?: "retrying…"}"
                )
            }
            scheduleReconnect(peer)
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
            // Peer closed connection
        } catch (error: Exception) {
            if (active.get()) {
                _state.update { it.copy(status = "TV link lost: ${error.localizedMessage ?: "reconnecting"}") }
            }
        } finally {
            if (socket === s) {
                active.set(false)
                stopHeartbeat()
                _state.update { it.copy(connected = false, connecting = false) }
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
                _state.update { it.copy(connected = false, status = "Pairing was revoked on the TV.") }
            }
            CompanionConstants.MessageType.DEVICE_INFO -> {
                _state.update {
                    it.copy(
                        accessibilityEnabled = p.optBoolean("accessibilityEnabled", false),
                        tvMicAvailable = p.optBoolean("tvMicAvailable", false)
                    )
                }
            }
            CompanionConstants.MessageType.APP_LIST -> {
                val apps = CompanionMessage.parseAppList(p)
                _state.update { it.copy(installedApps = apps) }
            }
            CompanionConstants.MessageType.ACTION_STATUS -> {
                val detail = p.optString("detail", "")
                val ok = p.optBoolean("ok", true)
                _state.update {
                    it.copy(
                        lastActionStatus = if (ok) "✓ $detail" else "✗ $detail",
                        lastActionOk = ok,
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

    // --- Commands ---
    fun pressKey(keyCode: Int) = sendControl(CompanionMessage.of(CompanionConstants.MessageType.CMD_KEY) {
        put("keyCode", keyCode)
    })

    fun launchApp(appQueryOrPackage: String, fallbackUrl: String? = null) = sendControl(
        CompanionMessage.of(CompanionConstants.MessageType.CMD_LAUNCH_APP) {
            put("app", appQueryOrPackage)
            if (!fallbackUrl.isNullOrBlank()) put("fallbackUrl", fallbackUrl)
        }
    )

    fun launchUrl(url: String) = sendControl(CompanionMessage.of(CompanionConstants.MessageType.CMD_LAUNCH_URL) {
        put("url", url)
    })

    fun mediaAction(action: MediaAction) = sendControl(CompanionMessage.of(CompanionConstants.MessageType.CMD_MEDIA) {
        put("action", action.name)
    })

    fun volumeAction(action: VolumeAction, levelPercent: Int? = null) = sendControl(
        CompanionMessage.of(CompanionConstants.MessageType.CMD_VOLUME) {
            put("action", action.name)
            if (levelPercent != null) put("level", levelPercent)
        }
    )

    fun sendText(text: String) = sendControl(CompanionMessage.of(CompanionConstants.MessageType.CMD_TEXT) {
        put("text", text)
    })

    fun refreshAppList() = sendControl(CompanionMessage.of(CompanionConstants.MessageType.CMD_LIST_APPS))

    fun selectMic(source: MicSource, muted: Boolean = source == MicSource.MUTED) = sendControl(
        CompanionMessage.of(CompanionConstants.MessageType.MIC_SELECT) {
            put("source", source.name)
            put("muted", muted)
        }
    )

    // --- Synchronized Assistant State ---
    fun syncAssistantState(state: AssistantState) = sendControl(
        CompanionMessage.of(CompanionConstants.MessageType.ASSISTANT_STATE) {
            put("state", state.name)
        }
    )

    fun syncPartialTranscript(text: String) = sendControl(
        CompanionMessage.of(CompanionConstants.MessageType.TRANSCRIPT_PARTIAL) {
            put("text", text)
        }
    )

    fun syncFinalTranscript(text: String) = sendControl(
        CompanionMessage.of(CompanionConstants.MessageType.TRANSCRIPT_FINAL) {
            put("text", text)
        }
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

    /** Streams a WAV file generated by Android TextToSpeech so the TV speaks in SEA FLOW's exact voice. */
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
        if (peer != null && currentPeer?.deviceId == peer.deviceId) {
            currentPeer = null
            _state.update { it.copy(connected = false, status = "Revoked ${peer.deviceName}") }
        }
    }

    private fun sendControl(message: CompanionMessage) {
        if (!isConnected()) return
        sendExecutor.execute {
            runCatching { sendControlNow(message) }
        }
    }

    private fun sendControlNow(message: CompanionMessage) {
        synchronized(writeLock) {
            val s = socket ?: return
            if (s.isClosed) return
            CompanionWire.writeControl(s.outputStream, message.toJsonString())
        }
    }

    fun sendPingNow() {
        sendControl(
            CompanionMessage.of(CompanionConstants.MessageType.PING) {
                put("ts", System.currentTimeMillis())
            }
        )
    }

    private fun startHeartbeat() {
        stopHeartbeat()
        heartbeatTask = scheduler.scheduleAtFixedRate({
            if (isConnected()) {
                sendPingNow()
            }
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
        _state.update { it.copy(connected = false, connecting = false, status = "Disconnected") }
    }

    override fun close() {
        disconnect()
        scheduler.shutdownNow()
        sendExecutor.shutdownNow()
    }
}
