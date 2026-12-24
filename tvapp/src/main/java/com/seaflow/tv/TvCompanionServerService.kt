package com.seaflow.tv

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.content.ContextCompat
import com.seaflow.shared.audio.SeaflowAudioCapture
import com.seaflow.shared.audio.TtsAudioPlayer
import com.seaflow.shared.protocol.AssistantState
import com.seaflow.shared.protocol.AssistantSyncSnapshot
import com.seaflow.shared.protocol.AudioEffectsStatus
import com.seaflow.shared.protocol.CompanionConstants
import com.seaflow.shared.protocol.CompanionIdentity
import com.seaflow.shared.protocol.CompanionMessage
import com.seaflow.shared.protocol.CompanionPairingProtocol
import com.seaflow.shared.protocol.CompanionPeerStore
import com.seaflow.shared.protocol.CompanionWire
import com.seaflow.shared.protocol.MediaAction
import com.seaflow.shared.protocol.MicSource
import com.seaflow.shared.protocol.NetworkUtils
import com.seaflow.shared.protocol.PairedPeer
import com.seaflow.shared.protocol.PairingQrPayload
import com.seaflow.shared.protocol.SeaflowMood
import com.seaflow.shared.protocol.SingleAliasX509KeyManager
import com.seaflow.shared.protocol.TtsAudioChunk
import com.seaflow.shared.protocol.VolumeAction
import com.seaflow.shared.protocol.PairingSessionManager
import com.seaflow.shared.voice.SeaflowVoiceProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.EOFException
import java.net.InetSocketAddress
import java.security.cert.X509Certificate
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket

data class PendingPairRequest(
    val phoneDeviceId: String,
    val phoneDeviceName: String,
    val phoneFingerprint: String,
    val verificationCode: String,
    val nonce: String,
    val decisionFuture: java.util.concurrent.CompletableFuture<Boolean> = java.util.concurrent.CompletableFuture()
)

data class TvCompanionUiState(
    val serverRunning: Boolean = false,
    val port: Int = CompanionConstants.DEFAULT_PORT,
    val localIp: String = "",
    val mdnsStatus: String = "Starting…",
    val qrPayload: PairingQrPayload? = null,
    val qrUri: String = "",
    val pairingRemainingSeconds: Long = 0L,
    val pendingPair: PendingPairRequest? = null,
    val pairedPeers: List<PairedPeer> = emptyList(),
    val connectedPhoneName: String? = null,
    val connectedPhoneId: String? = null,
    val lastStatus: String = "Ready to pair with SEA FLOW Mobile",
    val assistant: AssistantSyncSnapshot = AssistantSyncSnapshot(),
    val tvMicCapturing: Boolean = false,
    val tvMicMuted: Boolean = false,
    val tvEffects: AudioEffectsStatus = AudioEffectsStatus(),
    val voiceProfileName: String = "Indian English (en-IN)",
    val accessibilityEnabled: Boolean = false,
    val overlayPermissionGranted: Boolean = false,
    val recentEvents: List<String> = emptyList()
)

/**
 * Foreground Android TV companion server that provides:
 * - Mutual-TLS encrypted socket on port 6470
 * - mDNS advertisement (_seaflow._tcp.)
 * - Short-lived QR + 6-digit SAS pairing with replay protection and explicit user confirmation
 * - Strict fingerprint pinning and instant peer revocation
 * - Real TV command execution (app list, app launch, volume, media, links, accessibility nav)
 * - Synchronized assistant state + mascot mood + live audio level
 * - Streamed Phone TTS playback (exact same voice) with en-IN male fallback
 * - Optional TV microphone capture with NS/AEC/AGC and adaptive VAD
 */
class TvCompanionServerService : Service() {
    private lateinit var identity: CompanionIdentity
    private lateinit var peerStore: CompanionPeerStore
    private lateinit var sessionManager: PairingSessionManager
    private lateinit var commandExecutor: TvCommandExecutor
    private lateinit var ttsPlayer: TtsAudioPlayer

    private val running = AtomicBoolean(false)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val clientExecutor = Executors.newCachedThreadPool()
    private val activeClients = CopyOnWriteArrayList<ClientSession>()

    @Volatile
    private var serverSocket: SSLServerSocket? = null

    @Volatile
    private var nsdManager: NsdManager? = null

    @Volatile
    private var nsdListener: NsdManager.RegistrationListener? = null

    @Volatile
    private var multicastLock: WifiManager.MulticastLock? = null

    @Volatile
    private var fallbackTts: TextToSpeech? = null

    @Volatile
    private var tvAudioCapture: SeaflowAudioCapture? = null

    @Volatile
    private var pendingPairRef: PendingPairRequest? = null

    @Volatile
    private var lastSyncedAtMs: Long = 0L

    @Volatile
    private var lastAccessibilityEnabled: Boolean = false

    @Volatile
    private var lastOverlayGranted: Boolean = false

    @Volatile
    private var lastMicPermission: Boolean = false

    private val countdownRunnable = object : Runnable {
        override fun run() {
            if (!running.get()) return
            val currentIp = NetworkUtils.getPrimaryLocalIp().orEmpty()
            val savedIp = _uiState.value.localIp
            val ipChanged = currentIp.isNotBlank() && (savedIp.isBlank() || savedIp == "Unavailable" || savedIp != currentIp)
            val remaining = sessionManager.currentSessionRemainingSeconds()
            val accessNow = SeaflowAccessibilityService.isEnabledInSettings(this@TvCompanionServerService)
            val overlayNow = android.provider.Settings.canDrawOverlays(this@TvCompanionServerService)
            val micNow = ContextCompat.checkSelfPermission(
                this@TvCompanionServerService,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            val capsChanged = (accessNow != lastAccessibilityEnabled) ||
                (overlayNow != lastOverlayGranted) ||
                (micNow != lastMicPermission)
            lastAccessibilityEnabled = accessNow
            lastOverlayGranted = overlayNow
            lastMicPermission = micNow

            if (ipChanged || (remaining <= 0L && activeClients.isEmpty())) {
                refreshQrSession(forceRotate = remaining <= 0L || savedIp != currentIp)
            } else {
                _uiState.update {
                    it.copy(
                        pairingRemainingSeconds = remaining,
                        accessibilityEnabled = accessNow,
                        overlayPermissionGranted = overlayNow
                    )
                }
            }
            if (capsChanged) {
                broadcastDeviceInfoToAll()
            }
            if (activeClients.isEmpty() && _uiState.value.assistant.state.isActiveOverlayState &&
                System.currentTimeMillis() - lastSyncedAtMs > 12_000L
            ) {
                updateAssistantState { it.copy(state = AssistantState.STANDBY, audioLevel = 0f, partialTranscript = "") }
            }
            mainHandler.postDelayed(this, 1_000L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        identity = CompanionIdentity(this, alias = "seaflow-tv-identity")
        peerStore = CompanionPeerStore(this, prefsName = "seaflow_tv_peers")
        commandExecutor = TvCommandExecutor(this)
        lastAccessibilityEnabled = SeaflowAccessibilityService.isEnabledInSettings(this)
        lastOverlayGranted = android.provider.Settings.canDrawOverlays(this)
        lastMicPermission = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        SeaflowAccessibilityService.onStateChanged = {
            mainHandler.post {
                val now = SeaflowAccessibilityService.isEnabledInSettings(this)
                lastAccessibilityEnabled = now
                _uiState.update { it.copy(accessibilityEnabled = now) }
                broadcastDeviceInfoToAll()
            }
        }
        sessionManager = PairingSessionManager(
            deviceId = identity.deviceId,
            deviceName = identity.deviceName,
            fingerprintSha256 = identity.fingerprintSha256,
            clockMs = { android.os.SystemClock.elapsedRealtime() },
            wallClockSeconds = { System.currentTimeMillis() / 1000L }
        )
        ttsPlayer = TtsAudioPlayer { amp ->
            _uiState.update { st ->
                if (st.assistant.state == AssistantState.SPEAKING) {
                    st.copy(assistant = st.assistant.copy(audioLevel = amp))
                } else st
            }
        }
        createNotificationChannel()
        startForegroundSafe(includeMicType = false)
        initFallbackTts()
        startServerIfNeeded()
        mainHandler.post(countdownRunnable)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_REFRESH_QR -> refreshQrSession(forceRotate = true)
            ACTION_STOP_SERVER -> stopSelf()
            ACTION_TOGGLE_TV_MIC -> toggleTvMic()
            ACTION_MUTE_TV_MIC -> setTvMicMuted(intent.getBooleanExtra(EXTRA_MUTED, false))
        }
        return START_STICKY
    }

    fun refreshQrSession(forceRotate: Boolean = true) {
        val ip = NetworkUtils.getPrimaryLocalIp() ?: "Unavailable"
        val payload = sessionManager.createOrGetActiveSession(
            host = ip,
            port = CompanionConstants.DEFAULT_PORT,
            forceRotate = forceRotate
        )
        val uri = CompanionPairingProtocol.encodeQrPayload(payload)
        _uiState.update {
            it.copy(
                localIp = ip,
                qrPayload = payload,
                qrUri = uri,
                pairingRemainingSeconds = sessionManager.currentSessionRemainingSeconds(),
                pairedPeers = peerStore.listPeers()
            )
        }
    }

    fun decidePendingPairing(approved: Boolean) {
        val pending = pendingPairRef ?: return
        pending.decisionFuture.complete(approved)
        pendingPairRef = null
        _uiState.update {
            it.copy(
                pendingPair = null,
                lastStatus = if (approved) "Confirmed pairing with ${pending.phoneDeviceName}" else "Rejected pairing request"
            )
        }
    }

    fun revokePeer(deviceId: String) {
        val peer = peerStore.listPeers().firstOrNull { it.deviceId == deviceId }
        peerStore.revokePeer(deviceId)
        if (peer != null) {
            activeClients.filter { it.peerFingerprint == peer.fingerprintSha256 }.forEach { client ->
                runCatching { client.sendControl(CompanionMessage.of(CompanionConstants.MessageType.REVOKE)) }
                client.close()
            }
        }
        _uiState.update {
            it.copy(
                pairedPeers = peerStore.listPeers(),
                lastStatus = "Revoked paired device."
            )
        }
    }

    fun disconnectPhone() {
        activeClients.filter { it.authenticated }.forEach { client ->
            runCatching { client.sendControl(CompanionMessage.of(CompanionConstants.MessageType.SESSION_CLOSE)) }
            client.close()
        }
        recordEvent("Disconnected phone")
        _uiState.update {
            it.copy(
                connectedPhoneName = null,
                connectedPhoneId = null,
                lastStatus = "Phone disconnected — ready to reconnect"
            )
        }
    }

    fun toggleTvMic() {
        if (tvAudioCapture?.isRunning() == true) {
            stopTvMic()
        } else {
            startTvMic()
        }
    }

    fun setTvMicMuted(muted: Boolean) {
        tvAudioCapture?.setMuted(muted)
        _uiState.update {
            it.copy(
                tvMicMuted = muted,
                assistant = it.assistant.copy(micMuted = muted)
            )
        }
        broadcastMicStatus()
    }

    private fun startTvMic() {
        val hasMicPerm = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (!hasMicPerm) {
            _uiState.update { it.copy(lastStatus = "Grant TV microphone permission to enable TV listening.") }
            return
        }
        startForegroundSafe(includeMicType = true)
        val capture = SeaflowAudioCapture(
            sourceId = CompanionConstants.AUDIO_SOURCE_TV,
            onPacket = { packet, prosody ->
                if (!packet.muted && _uiState.value.assistant.activeMic != MicSource.PHONE) {
                    _uiState.update {
                        it.copy(
                            assistant = it.assistant.copy(
                                audioLevel = prosody.normalizedLevel
                            )
                        )
                    }
                    // Stream audio packets to authenticated paired phone(s).
                    activeClients.filter { it.authenticated }.forEach { client ->
                        client.trySendAudio(packet)
                    }
                }
            },
            onEffectsChanged = { fx ->
                _uiState.update {
                    it.copy(
                        tvEffects = fx,
                        assistant = it.assistant.copy(tvEffects = fx)
                    )
                }
                broadcastMicStatus()
            },
            onStatus = { status ->
                _uiState.update { it.copy(lastStatus = status) }
            }
        )
        tvAudioCapture = capture
        capture.setMuted(_uiState.value.tvMicMuted)
        capture.start()
        _uiState.update {
            it.copy(
                tvMicCapturing = true,
                assistant = it.assistant.copy(tvMicAvailable = true)
            )
        }
        broadcastMicStatus()
    }

    private fun stopTvMic() {
        tvAudioCapture?.stop()
        tvAudioCapture = null
        _uiState.update {
            it.copy(
                tvMicCapturing = false,
                tvEffects = AudioEffectsStatus(),
                assistant = it.assistant.copy(tvMicAvailable = false, tvEffects = AudioEffectsStatus(), audioLevel = 0f)
            )
        }
        broadcastMicStatus()
    }

    private fun broadcastMicStatus() {
        val st = _uiState.value
        val msg = CompanionMessage.of(CompanionConstants.MessageType.MIC_STATUS) {
            put("activeMic", st.assistant.activeMic.name)
            put("muted", st.tvMicMuted)
            put("tvMicAvailable", st.tvMicCapturing)
            put("tvEffects", st.tvEffects.toJson())
        }
        activeClients.filter { it.authenticated }.forEach { it.sendControlSafe(msg) }
    }

    private fun startServerIfNeeded() {
        if (!running.compareAndSet(false, true)) return
        refreshQrSession(forceRotate = true)
        Thread({ acceptLoop() }, "seaflow-tv-server").apply {
            isDaemon = true
            start()
        }
        registerMdnsService()
    }

    private fun acceptLoop() {
        try {
            val capturedCert = AtomicReference<X509Certificate?>()
            val sslContext = identity.createPairingSslContext(capturedCert)
            val server = sslContext.serverSocketFactory.createServerSocket() as SSLServerSocket
            server.reuseAddress = true
            server.needClientAuth = true
            SingleAliasX509KeyManager.configureCompatibleTls(server)
            server.bind(InetSocketAddress(CompanionConstants.DEFAULT_PORT))
            serverSocket = server

            _uiState.update {
                it.copy(
                    serverRunning = true,
                    port = server.localPort,
                    lastStatus = "Listening securely on port ${server.localPort}"
                )
            }

            while (running.get() && !server.isClosed) {
                val socket = server.accept() as SSLSocket
                clientExecutor.execute { handleConnection(socket) }
            }
        } catch (error: Exception) {
            if (running.get()) {
                _uiState.update {
                    it.copy(
                        serverRunning = false,
                        lastStatus = "Server error: ${error.localizedMessage ?: error.javaClass.simpleName}"
                    )
                }
            }
        }
    }

    private fun handleConnection(socket: SSLSocket) {
        var session: ClientSession? = null
        try {
            socket.soTimeout = CompanionConstants.PAIRING_SOCKET_TIMEOUT_MS
            socket.startHandshake()
            val clientCerts = socket.session.peerCertificates
            val clientCert = clientCerts.firstOrNull() as? X509Certificate
                ?: throw SecurityException("Client did not present an X.509 certificate.")
            val clientFp = CompanionPairingProtocol.certificateFingerprint(clientCert).lowercase()
            val remoteIp = socket.inetAddress?.hostAddress.orEmpty()

            val knownPeer = peerStore.findByFingerprint(clientFp)
            val client = ClientSession(socket, clientFp, knownPeer != null)
            session = client

            if (knownPeer != null) {
                // Authenticated pinned peer: allow full two-way companion session!
                peerStore.updateEndpoint(clientFp, remoteIp, socket.port)
                activeClients.add(client)
                socket.soTimeout = CompanionConstants.HEARTBEAT_TIMEOUT_MS.toInt()
                recordEvent("Connected · ${knownPeer.deviceName} ($remoteIp)")
                _uiState.update {
                    it.copy(
                        connectedPhoneName = knownPeer.deviceName,
                        connectedPhoneId = knownPeer.deviceId,
                        pairedPeers = peerStore.listPeers(),
                        lastStatus = "Connected to ${knownPeer.deviceName}"
                    )
                }
                sendInitialTvSnapshot(client)
                clientReadLoop(client, knownPeer)
            } else {
                // Untrusted peer: permit ONLY one-time QR pairing exchange with TV-side SAS confirmation.
                handlePairingHandshake(client, clientFp, remoteIp)
            }
        } catch (_: EOFException) {
            // Normal disconnect
        } catch (error: Exception) {
            val detail = "${error.javaClass.simpleName}: ${error.localizedMessage ?: "closed"}"
            val hasActiveAuth = activeClients.any { it.authenticated && it !== session }
            if (running.get() && !detail.contains("Socket closed", ignoreCase = true)) {
                recordEvent("Link notice: $detail")
            }
            if (!hasActiveAuth && running.get()) {
                _uiState.update {
                    it.copy(lastStatus = "Waiting for phone ($detail)")
                }
            }
        } finally {
            session?.let {
                activeClients.remove(it)
                it.close()
            }
            if (activeClients.none { it.authenticated }) {
                _uiState.update {
                    it.copy(
                        connectedPhoneName = null,
                        connectedPhoneId = null,
                        assistant = it.assistant.copy(state = AssistantState.STANDBY, audioLevel = 0f, partialTranscript = "")
                    )
                }
                syncOverlay()
            }
        }
    }

    private fun handlePairingHandshake(client: ClientSession, phoneFingerprint: String, remoteIp: String) {
        val frame = CompanionWire.readFrame(client.inputStream)
        if (frame.type != CompanionConstants.FRAME_CONTROL) {
            throw SecurityException("Unpaired device sent non-control frame.")
        }
        val req = CompanionMessage.parse(String(frame.payload, Charsets.UTF_8))
        if (req.type != CompanionConstants.MessageType.PAIR_REQUEST) {
            client.sendControlSafe(
                CompanionMessage.of(CompanionConstants.MessageType.PAIR_RESULT) {
                    put("accepted", false)
                    put("reason", "Pairing required before sending commands.")
                }
            )
            throw SecurityException("Unpaired device rejected (type=${req.type}).")
        }

        val phoneId = req.payload.optString("deviceId", "").trim()
        val phoneName = req.payload.optString("deviceName", "SEA FLOW Phone").trim().take(40)
        val nonce = req.payload.optString("nonce", "").trim()
        val manualFallback = req.payload.optBoolean("manual", false)

        if (phoneId.isBlank()) {
            rejectPairing(client, "Phone device ID missing.")
            return
        }

        val claim = sessionManager.validateAndClaimAttempt(nonce, allowManualSession = manualFallback)
        if (claim.isFailure) {
            rejectPairing(client, claim.exceptionOrNull()?.message ?: "Pairing rejected.")
            return
        }
        val activeNonce = claim.getOrThrow()

        try {
            val sasCode = CompanionPairingProtocol.deriveVerificationCode(
                protocolVersion = CompanionConstants.PROTOCOL_VERSION,
                nonceHex = activeNonce,
                tvFingerprintHex = identity.fingerprintSha256,
                phoneFingerprintHex = phoneFingerprint,
                tvDeviceId = identity.deviceId,
                phoneDeviceId = phoneId
            )

            // Send challenge containing TV identity and verification code hint.
            client.sendControl(
                CompanionMessage.of(CompanionConstants.MessageType.PAIR_CHALLENGE) {
                    put("tvDeviceId", identity.deviceId)
                    put("tvDeviceName", identity.deviceName)
                    put("nonce", activeNonce)
                    put("sasCode", sasCode)
                }
            )

            // Wait for phone confirmation frame.
            val confirmFrame = CompanionWire.readFrame(client.inputStream)
            val confirmMsg = CompanionMessage.parse(String(confirmFrame.payload, Charsets.UTF_8))
            if (confirmMsg.type != CompanionConstants.MessageType.PAIR_CONFIRM) {
                rejectPairing(client, "Pairing cancelled on phone.")
                return
            }

            // Prompt explicit TV-side confirmation showing the same 6-digit SAS code.
            val pending = PendingPairRequest(
                phoneDeviceId = phoneId,
                phoneDeviceName = phoneName,
                phoneFingerprint = phoneFingerprint,
                verificationCode = sasCode,
                nonce = activeNonce
            )
            pendingPairRef = pending
            _uiState.update {
                it.copy(
                    pendingPair = pending,
                    lastStatus = "Confirm code ${CompanionPairingProtocol.formatCodeForDisplay(sasCode)} for $phoneName"
                )
            }

            val approved: Boolean = runCatching {
                pending.decisionFuture.get(60L, java.util.concurrent.TimeUnit.SECONDS)
            }.getOrDefault(false)
            if (pendingPairRef === pending) pendingPairRef = null
            _uiState.update { it.copy(pendingPair = null) }

            if (!approved) {
                rejectPairing(client, "Pairing was rejected or timed out on TV.")
                return
            }

            // Both devices confirmed: pin peer fingerprint & consume nonce permanently.
            val peer = PairedPeer(
                deviceId = phoneId,
                deviceName = phoneName,
                fingerprintSha256 = phoneFingerprint,
                lastHost = remoteIp,
                lastPort = CompanionConstants.DEFAULT_PORT,
                pairedAtMs = System.currentTimeMillis()
            )
            peerStore.savePeer(peer)
            sessionManager.consumeAndRotateAfterCompletion(activeNonce)

            client.sendControl(
                CompanionMessage.of(CompanionConstants.MessageType.PAIR_RESULT) {
                    put("accepted", true)
                    put("tvDeviceId", identity.deviceId)
                    put("tvDeviceName", identity.deviceName)
                }
            )
            refreshQrSession(forceRotate = true)
            recordEvent("Paired with $phoneName ($remoteIp)")
            _uiState.update {
                it.copy(
                    pairedPeers = peerStore.listPeers(),
                    lastStatus = "Paired with $phoneName!"
                )
            }
            // Allow phone to finish reading PAIR_RESULT before finally closes the pairing socket.
            runCatching { Thread.sleep(350L) }
        } finally {
            sessionManager.releaseAttempt()
        }
    }

    private fun rejectPairing(client: ClientSession, reason: String) {
        client.sendControlSafe(
            CompanionMessage.of(CompanionConstants.MessageType.PAIR_RESULT) {
                put("accepted", false)
                put("reason", reason)
            }
        )
        runCatching { Thread.sleep(150L) }
        _uiState.update { it.copy(lastStatus = reason) }
    }

    private fun buildDeviceInfoMessage(): CompanionMessage {
        val caps = commandExecutor.currentCapabilities()
        return CompanionMessage.of(CompanionConstants.MessageType.DEVICE_INFO) {
            put("deviceId", identity.deviceId)
            put("deviceName", identity.deviceName)
            put("model", "${Build.MANUFACTURER} ${Build.MODEL}".trim())
            put("accessibilityEnabled", caps.accessibilityEnabled)
            put("tvMicAvailable", caps.micPermission)
            put("capabilities", caps.toJson())
            put("voiceProfile", _uiState.value.voiceProfileName)
        }
    }

    private fun broadcastDeviceInfoToAll() {
        val msg = buildDeviceInfoMessage()
        activeClients.filter { it.authenticated }.forEach { it.sendControlSafe(msg) }
    }

    private fun sendInitialTvSnapshot(client: ClientSession) {
        client.sendControlSafe(buildDeviceInfoMessage())
        client.sendControlSafe(CompanionMessage.appListMessage(commandExecutor.listInstalledApps()))
        broadcastMicStatus()
    }

    private fun clientReadLoop(client: ClientSession, peer: PairedPeer) {
        while (running.get() && client.open) {
            val frame = CompanionWire.readFrame(client.inputStream)
            lastSyncedAtMs = System.currentTimeMillis()
            when (frame.type) {
                CompanionConstants.FRAME_CONTROL -> {
                    val msg = CompanionMessage.parse(String(frame.payload, Charsets.UTF_8))
                    handleControlMessage(client, peer, msg)
                }
                CompanionConstants.FRAME_TTS_AUDIO -> {
                    val chunk = TtsAudioChunk.decode(frame.payload)
                    ttsPlayer.write(chunk.pcmBytes)
                }
                CompanionConstants.FRAME_MIC_AUDIO -> {
                    // Phone may optionally relay packets; keep reader drained safely.
                }
            }
        }
    }

    private fun handleControlMessage(client: ClientSession, peer: PairedPeer, msg: CompanionMessage) {
        val p = msg.payload
        when (msg.type) {
            CompanionConstants.MessageType.PING -> {
                client.sendControlSafe(
                    CompanionMessage.of(CompanionConstants.MessageType.PONG) {
                        put("echoTs", p.optLong("ts", msg.timestampMs))
                    }
                )
            }
            CompanionConstants.MessageType.HELLO -> {
                sendInitialTvSnapshot(client)
            }
            CompanionConstants.MessageType.SESSION_CLOSE -> {
                client.close()
            }
            CompanionConstants.MessageType.REVOKE -> {
                revokePeer(peer.deviceId)
            }
            CompanionConstants.MessageType.ASSISTANT_STATE -> {
                val newState = AssistantState.fromString(p.optString("state"))
                updateAssistantState {
                    it.copy(
                        state = newState,
                        audioLevel = if (newState == AssistantState.STANDBY) 0f else it.audioLevel,
                        updatedAtMs = msg.timestampMs
                    )
                }
            }
            CompanionConstants.MessageType.TRANSCRIPT_PARTIAL -> {
                updateAssistantState {
                    it.copy(partialTranscript = p.optString("text", ""), updatedAtMs = msg.timestampMs)
                }
            }
            CompanionConstants.MessageType.TRANSCRIPT_FINAL -> {
                updateAssistantState {
                    it.copy(
                        finalTranscript = p.optString("text", ""),
                        partialTranscript = "",
                        updatedAtMs = msg.timestampMs
                    )
                }
            }
            CompanionConstants.MessageType.ASSISTANT_TEXT -> {
                val text = p.optString("text", "")
                val speakOnTv = p.optBoolean("speakLocally", false)
                updateAssistantState {
                    it.copy(assistantText = text, updatedAtMs = msg.timestampMs)
                }
                if (speakOnTv && text.isNotBlank()) {
                    speakFallback(text)
                }
            }
            CompanionConstants.MessageType.MOOD_UPDATE -> {
                updateAssistantState {
                    it.copy(
                        mood = SeaflowMood.fromString(p.optString("mood")),
                        moodCaption = p.optString("caption", it.moodCaption),
                        moodConfidence = p.optDouble("confidence", 0.0).toFloat(),
                        updatedAtMs = msg.timestampMs
                    )
                }
            }
            CompanionConstants.MessageType.AUDIO_LEVEL -> {
                val level = p.optDouble("level", 0.0).toFloat().coerceIn(0f, 1f)
                _uiState.update { it.copy(assistant = it.assistant.copy(audioLevel = level)) }
            }
            CompanionConstants.MessageType.TTS_AUDIO_START -> {
                val sampleRate = p.optInt("sampleRate", 22_050)
                val channels = p.optInt("channels", 1)
                updateAssistantState { it.copy(state = AssistantState.SPEAKING) }
                ttsPlayer.start(sampleRate, channels)
            }
            CompanionConstants.MessageType.TTS_AUDIO_END -> {
                ttsPlayer.finish()
                updateAssistantState { it.copy(state = AssistantState.STANDBY, audioLevel = 0f) }
            }
            CompanionConstants.MessageType.CMD_LIST_APPS -> {
                client.sendControlSafe(CompanionMessage.appListMessage(commandExecutor.listInstalledApps()))
            }
            CompanionConstants.MessageType.CMD_LAUNCH_APP -> {
                val query = p.optString("app", p.optString("packageName", ""))
                val fallback = p.optString("fallbackUrl", "").takeIf { it.isNotBlank() }
                val result = commandExecutor.launchApp(query, fallback)
                reportCommandResult(client, result, p.optInt("cmdId", -1))
            }
            CompanionConstants.MessageType.CMD_LAUNCH_URL -> {
                val result = commandExecutor.launchUrl(p.optString("url", ""))
                reportCommandResult(client, result, p.optInt("cmdId", -1))
            }
            CompanionConstants.MessageType.CMD_SEARCH -> {
                val result = commandExecutor.search(p.optString("query", ""))
                reportCommandResult(client, result, p.optInt("cmdId", -1))
            }
            CompanionConstants.MessageType.CMD_KEY -> {
                val result = commandExecutor.pressKey(p.optInt("keyCode", -1))
                reportCommandResult(client, result, p.optInt("cmdId", -1))
            }
            CompanionConstants.MessageType.CMD_VOLUME -> {
                val action = VolumeAction.fromString(p.optString("action"))
                val level = if (p.has("level")) p.optInt("level") else null
                val result = if (action != null) commandExecutor.adjustVolume(action, level)
                else TvCommandResult(false, "Volume", "Unsupported volume action.")
                reportCommandResult(client, result, p.optInt("cmdId", -1))
            }
            CompanionConstants.MessageType.CMD_MEDIA -> {
                val action = MediaAction.fromString(p.optString("action"))
                val result = if (action != null) commandExecutor.mediaAction(action)
                else TvCommandResult(false, "Media", "Unsupported media action.")
                reportCommandResult(client, result, p.optInt("cmdId", -1))
            }
            CompanionConstants.MessageType.CMD_TEXT -> {
                val result = commandExecutor.typeText(p.optString("text", ""))
                reportCommandResult(client, result, p.optInt("cmdId", -1))
            }
            CompanionConstants.MessageType.MIC_SELECT -> {
                val source = MicSource.fromString(p.optString("source"))
                val muted = p.optBoolean("muted", source == MicSource.MUTED)
                _uiState.update {
                    it.copy(
                        tvMicMuted = muted,
                        assistant = it.assistant.copy(activeMic = source, micMuted = muted)
                    )
                }
                if (source == MicSource.TV || source == MicSource.AUTO) {
                    if (tvAudioCapture?.isRunning() != true) startTvMic()
                    setTvMicMuted(muted)
                } else {
                    setTvMicMuted(true)
                }
                broadcastMicStatus()
            }
        }
    }

    fun recordEvent(line: String) {
        val time = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date())
        _uiState.update { st ->
            st.copy(recentEvents = (listOf("$time  ·  $line") + st.recentEvents).take(10))
        }
    }

    fun testAssistantVoice() {
        val phrase = "Namaste! SEA FLOW TV is online and ready for your commands."
        updateAssistantState {
            it.copy(
                state = AssistantState.SPEAKING,
                assistantText = phrase,
                lastAction = "Voice self-test running"
            )
        }
        recordEvent("Voice self-test played")
        speakFallback(phrase)
    }

    private fun reportCommandResult(client: ClientSession, result: TvCommandResult, cmdId: Int = -1) {
        val prefix = if (result.ok) "✓" else "✗"
        recordEvent("$prefix ${result.action}: ${result.detail}")
        updateAssistantState { it.copy(lastAction = "$prefix ${result.detail}") }
        client.sendControlSafe(
            CompanionMessage.of(CompanionConstants.MessageType.ACTION_STATUS) {
                if (cmdId >= 0) put("cmdId", cmdId)
                put("ok", result.ok)
                put("action", result.action)
                put("detail", result.detail)
            }
        )
    }

    private fun updateAssistantState(transform: (AssistantSyncSnapshot) -> AssistantSyncSnapshot) {
        _uiState.update { it.copy(assistant = transform(it.assistant)) }
        syncOverlay()
    }

    private fun syncOverlay() {
        val snap = _uiState.value.assistant
        TvAssistantOverlayService.update(this, snap)
    }

    private fun initFallbackTts() {
        fallbackTts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                fallbackTts?.let { engine ->
                    val label = SeaflowVoiceProfile.applyTo(engine, SeaflowMood.NEUTRAL)
                    _uiState.update { it.copy(voiceProfileName = label) }
                    engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {
                            updateAssistantState { it.copy(state = AssistantState.SPEAKING) }
                        }

                        override fun onDone(utteranceId: String?) {
                            updateAssistantState { it.copy(state = AssistantState.STANDBY, audioLevel = 0f) }
                        }

                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) {
                            updateAssistantState { it.copy(state = AssistantState.STANDBY, audioLevel = 0f) }
                        }
                    })
                }
            }
        }
    }

    private fun speakFallback(text: String) {
        val engine = fallbackTts ?: return
        SeaflowVoiceProfile.applyTo(engine, _uiState.value.assistant.mood)
        engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "seaflow-tv-${System.nanoTime()}")
    }

    private fun registerMdnsService() {
        try {
            val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            multicastLock = wifi.createMulticastLock("seaflow-tv-mdns").apply {
                setReferenceCounted(false)
                acquire()
            }
            val nsd = getSystemService(Context.NSD_SERVICE) as NsdManager
            nsdManager = nsd
            val info = NsdServiceInfo().apply {
                serviceName = "SEAFLOW-${identity.deviceId.takeLast(6).uppercase()}"
                serviceType = CompanionConstants.MDNS_SERVICE_TYPE
                port = CompanionConstants.DEFAULT_PORT
                setAttribute("id", identity.deviceId)
                setAttribute("name", identity.deviceName.take(32))
                setAttribute("v", CompanionConstants.PROTOCOL_VERSION.toString())
                setAttribute("fp", CompanionPairingProtocol.fingerprintPrefix(identity.fingerprintSha256, 16))
            }
            val listener = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {
                    _uiState.update { it.copy(mdnsStatus = "Discoverable as ${serviceInfo.serviceName}") }
                }

                override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    _uiState.update { it.copy(mdnsStatus = "mDNS error $errorCode (use QR or IP)") }
                }

                override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) = Unit
                override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
            }
            nsdListener = listener
            nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (error: Exception) {
            _uiState.update { it.copy(mdnsStatus = "mDNS unavailable (use QR or IP)") }
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "SEA FLOW TV Companion",
                    NotificationManager.IMPORTANCE_LOW
                )
            )
        }
    }

    private fun startForegroundSafe(includeMicType: Boolean) {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        val notification = builder
            .setContentTitle("SEA FLOW TV Companion")
            .setContentText(if (includeMicType) "Secure link & TV microphone active" else "Secure pairing & remote server active")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val type = if (includeMicType && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            }
            startForeground(NOTIFICATION_ID, notification, type)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    override fun onDestroy() {
        running.set(false)
        SeaflowAccessibilityService.onStateChanged = null
        mainHandler.removeCallbacks(countdownRunnable)
        stopTvMic()
        ttsPlayer.stop()
        pendingPairRef?.decisionFuture?.complete(false)
        activeClients.forEach { it.close() }
        activeClients.clear()
        runCatching { serverSocket?.close() }
        nsdListener?.let { listener ->
            runCatching { nsdManager?.unregisterService(listener) }
        }
        runCatching { multicastLock?.takeIf { it.isHeld }?.release() }
        fallbackTts?.stop()
        fallbackTts?.shutdown()
        clientExecutor.shutdownNow()
        TvAssistantOverlayService.hide(this)
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private class ClientSession(
        private val socket: SSLSocket,
        val peerFingerprint: String,
        val authenticated: Boolean
    ) {
        val inputStream = socket.inputStream
        private val outputStream = socket.outputStream
        private val writeLock = Any()

        @Volatile
        var open: Boolean = true
            private set

        fun sendControl(message: CompanionMessage) {
            synchronized(writeLock) {
                if (!open || socket.isClosed) return
                CompanionWire.writeControl(outputStream, message.toJsonString())
                outputStream.flush()
            }
        }

        fun sendControlSafe(message: CompanionMessage) {
            runCatching { sendControl(message) }.onFailure { close() }
        }

        fun trySendAudio(packet: com.seaflow.shared.protocol.AudioPacket) {
            if (!open || socket.isClosed) return
            runCatching {
                synchronized(writeLock) {
                    if (!open || socket.isClosed) return
                    CompanionWire.writeAudio(outputStream, packet)
                }
            }.onFailure { close() }
        }

        fun close() {
            open = false
            runCatching { socket.close() }
        }
    }

    companion object {
        const val ACTION_REFRESH_QR = "com.seaflow.tv.REFRESH_QR"
        const val ACTION_STOP_SERVER = "com.seaflow.tv.STOP_SERVER"
        const val ACTION_TOGGLE_TV_MIC = "com.seaflow.tv.TOGGLE_TV_MIC"
        const val ACTION_MUTE_TV_MIC = "com.seaflow.tv.MUTE_TV_MIC"
        const val EXTRA_MUTED = "muted"
        private const val CHANNEL_ID = "seaflow_tv_companion"
        private const val NOTIFICATION_ID = 4201

        private val _uiState = MutableStateFlow(TvCompanionUiState())
        val uiState: StateFlow<TvCompanionUiState> = _uiState.asStateFlow()

        @Volatile
        var instance: TvCompanionServerService? = null
            private set
    }
}
