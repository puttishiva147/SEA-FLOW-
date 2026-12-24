package com.seaflow.remote

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.seaflow.remote.protocol.CompanionClient
import com.seaflow.remote.protocol.TvPairingClient
import com.seaflow.remote.protocol.TvRemoteClient
import com.seaflow.shared.protocol.CompanionConstants
import com.seaflow.shared.protocol.CompanionPairingProtocol
import com.seaflow.shared.protocol.PairedPeer
import com.seaflow.shared.protocol.PairingQrPayload
import com.seaflow.shared.ui.GlassCard
import com.seaflow.shared.ui.OceanBackground
import com.seaflow.shared.ui.SeaflowColors
import com.seaflow.shared.ui.SeaflowTheme
import com.seaflow.shared.ui.StgFooter
import com.seaflow.shared.ui.TactileButton
import com.seaflow.shared.ui.rememberSeaflowHaptics
import com.seaflow.shared.voice.VoiceCommandParser
import java.util.Base64
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

enum class TvCandidateType {
    SEAFLOW_COMPANION,
    ANDROID_TV_REMOTE_V2
}

data class TvCandidate(
    val name: String,
    val host: String,
    val port: Int,
    val service: String,
    val type: TvCandidateType
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            SeaflowTheme {
                SeaflowMobileApp(this)
            }
        }
    }
}

private class TvDiscoveryController(
    context: Context,
    private val onUpdate: (String, List<TvCandidate>, Boolean) -> Unit
) {
    private val appContext = context.applicationContext
    private val nsd = appContext.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val wifi = appContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private val main = Handler(Looper.getMainLooper())
    private val listeners = mutableListOf<NsdManager.DiscoveryListener>()
    private val found = linkedMapOf<String, TvCandidate>()
    private var multicastLock: WifiManager.MulticastLock? = null
    private var scanning = false

    private val scanTimeout = Runnable {
        finishScan(
            if (found.isEmpty()) "No TVs advertised yet. Try Scan QR Code on SEA FLOW TV or enter the TV's IP."
            else "Found ${found.size} TV service(s)."
        )
    }

    fun start() {
        stop()
        found.clear()
        publish("Scanning Wi-Fi for SEA FLOW TV & Android TV Remote…", true)
        try {
            multicastLock = wifi.createMulticastLock("seaflow-mdns").apply {
                setReferenceCounted(false)
                acquire()
            }
            scanning = true
            discoverService(CompanionConstants.MDNS_SERVICE_TYPE, TvCandidateType.SEAFLOW_COMPANION)
            discoverService(CompanionConstants.ANDROID_TV_REMOTE_MDNS_TYPE, TvCandidateType.ANDROID_TV_REMOTE_V2)
            main.postDelayed(scanTimeout, 12_000)
        } catch (error: Exception) {
            finishScan("Scan failed: ${error.localizedMessage ?: "unknown error"}")
        }
    }

    private fun discoverService(serviceType: String, candidateType: TvCandidateType) {
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) = Unit

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                runCatching {
                    @Suppress("DEPRECATION")
                    nsd.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) = Unit

                        @Suppress("DEPRECATION")
                        override fun onServiceResolved(info: NsdServiceInfo) {
                            val address = info.host?.hostAddress ?: return
                            val item = TvCandidate(
                                name = info.serviceName,
                                host = address,
                                port = info.port,
                                service = info.serviceType,
                                type = candidateType
                            )
                            found["${candidateType.name}:$address:${info.port}"] = item
                            publish("Found ${found.size} TV service(s).", scanning)
                        }
                    })
                }
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                val key = found.entries.firstOrNull {
                    it.value.name == serviceInfo.serviceName && it.value.type == candidateType
                }?.key
                if (key != null) found.remove(key)
                publish("Found ${found.size} TV service(s).", scanning)
            }

            override fun onDiscoveryStopped(type: String) = Unit
            override fun onStartDiscoveryFailed(type: String, errorCode: Int) = Unit
            override fun onStopDiscoveryFailed(type: String, errorCode: Int) = Unit
        }
        listeners += listener
        runCatching { nsd.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener) }
    }

    fun stop() {
        main.removeCallbacks(scanTimeout)
        listeners.toList().forEach { runCatching { nsd.stopServiceDiscovery(it) } }
        listeners.clear()
        scanning = false
        releaseMulticastLock()
    }

    private fun finishScan(message: String) {
        stop()
        publish(message, false)
    }

    private fun releaseMulticastLock() {
        runCatching { multicastLock?.takeIf { it.isHeld }?.release() }
        multicastLock = null
    }

    private fun publish(message: String, active: Boolean) {
        val snapshot = found.values.toList()
        main.post { onUpdate(message, snapshot, active) }
    }

    fun close() = stop()
}

@Composable
private fun SeaflowMobileApp(context: Context) {
    val haptics = rememberSeaflowHaptics()
    val preferences = remember(context) { context.getSharedPreferences("seaflow_tv_pairing", Context.MODE_PRIVATE) }
    val companionClient = remember(context) {
        CompanionSessionHolder.companionClient ?: CompanionClient(context.applicationContext).also {
            CompanionSessionHolder.companionClient = it
        }
    }
    val companionState by companionClient.state.collectAsState()
    val voiceState by VoiceListeningService.snapshot.collectAsState()

    var companionPeers by remember { mutableStateOf(companionClient.peerStore.listPeers()) }
    var atvSavedHost by remember { mutableStateOf(preferences.getString("paired_tv_host", null)) }
    var atvSavedName by remember { mutableStateOf(preferences.getString("paired_tv_name", null)) }
    var atvSavedCert by remember { mutableStateOf(preferences.getString("paired_tv_certificate", null)) }
    val hasAnySaved = companionPeers.isNotEmpty() || (!atvSavedHost.isNullOrBlank() && !atvSavedCert.isNullOrBlank())

    var stage by remember { mutableStateOf(if (hasAnySaved) "connected" else "welcome") }
    var tvNickname by remember {
        mutableStateOf(
            preferences.getString("tv_nickname", VoiceCommandParser.DEFAULT_WAKE_NAME)
                ?.takeIf { it.isNotBlank() && !it.equals("Nexa", true) }
                ?: VoiceCommandParser.DEFAULT_WAKE_NAME
        )
    }
    var preferOffline by remember { mutableStateOf(preferences.getBoolean("prefer_offline_recognition", false)) }

    var atvRemoteClient by remember { mutableStateOf(CompanionSessionHolder.atvRemoteClient) }
    var remoteStatus by remember { mutableStateOf("Ready") }
    var scanning by remember { mutableStateOf(false) }
    var scanStatus by remember { mutableStateOf("Ready to discover TVs on Wi-Fi") }
    var devices by remember { mutableStateOf(emptyList<TvCandidate>()) }
    var manualHost by remember { mutableStateOf("") }

    var atvPin by remember { mutableStateOf("") }
    var pendingTvName by remember { mutableStateOf("") }
    var pendingTvHost by remember { mutableStateOf("") }
    var pairingStatus by remember { mutableStateOf("") }
    var pairingBusy by remember { mutableStateOf(false) }
    var atvPairingSession by remember { mutableStateOf<TvPairingClient.PairingSession?>(null) }
    val atvSessionRef = remember { AtomicReference<TvPairingClient.PairingSession?>(null) }
    var companionPairingHandle by remember { mutableStateOf<CompanionClient.PairingHandle?>(null) }

    val executor = remember { Executors.newSingleThreadExecutor() }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val discovery = remember(context) {
        TvDiscoveryController(context) { message, results, active ->
            scanStatus = message
            devices = results
            scanning = active
        }
    }

    DisposableEffect(discovery) {
        onDispose {
            discovery.close()
            atvSessionRef.getAndSet(null)?.close()
            companionPairingHandle?.cancel()
            executor.shutdownNow()
        }
    }

    fun startAtvPairing(hostValue: String, displayName: String) {
        val host = hostValue.trim()
        if (host.isBlank() || host.any(Char::isWhitespace)) {
            haptics.error()
            pairingStatus = "Enter a valid TV IP address."
            return
        }
        atvPairingSession?.close()
        pairingBusy = true
        pendingTvName = displayName
        pendingTvHost = host
        pairingStatus = "Opening Android TV Remote pairing to $displayName…"
        executor.execute {
            try {
                val session = TvPairingClient(context.applicationContext).begin(host)
                mainHandler.post {
                    haptics.wake()
                    atvPairingSession = session
                    atvSessionRef.set(session)
                    pairingBusy = false
                    atvPin = ""
                    pairingStatus = "Enter the 6-character code shown on your TV."
                    stage = "pair_atv"
                }
            } catch (error: Exception) {
                mainHandler.post {
                    haptics.error()
                    pairingBusy = false
                    pairingStatus = error.localizedMessage ?: "Could not start TV pairing."
                }
            }
        }
    }

    fun startCompanionPairing(host: String, port: Int = CompanionConstants.DEFAULT_PORT, qrPayload: PairingQrPayload? = null) {
        pairingBusy = true
        pairingStatus = "Connecting securely to $host:$port…"
        executor.execute {
            try {
                val handle = companionClient.beginPairing(host, port, qrPayload)
                mainHandler.post {
                    haptics.wake()
                    companionPairingHandle?.cancel()
                    companionPairingHandle = handle
                    pairingBusy = false
                    pairingStatus = "Match this 6-digit code with your TV screen."
                    stage = "pair_companion_sas"
                }
            } catch (error: Exception) {
                mainHandler.post {
                    haptics.error()
                    pairingBusy = false
                    pairingStatus = error.localizedMessage ?: "Companion pairing failed."
                }
            }
        }
    }

    fun openUnifiedRemote(companionPeer: PairedPeer?) {
        haptics.tap()
        preferences.edit().putString("tv_nickname", tvNickname.ifBlank { VoiceCommandParser.DEFAULT_WAKE_NAME }).apply()
        if (companionPeer != null) {
            companionClient.connectPinned(companionPeer)
        }
        val host = atvSavedHost
        val cert = atvSavedCert
        if (!host.isNullOrBlank() && !cert.isNullOrBlank()) {
            remoteStatus = "Connecting Android TV Remote…"
            executor.execute {
                try {
                    val client = TvRemoteClient(context.applicationContext, host, Base64.getDecoder().decode(cert)) { msg ->
                        mainHandler.post { remoteStatus = msg }
                    }
                    mainHandler.post {
                        haptics.success()
                        CompanionSessionHolder.atvRemoteClient?.close()
                        CompanionSessionHolder.atvRemoteClient = client
                        atvRemoteClient = client
                        remoteStatus = "Connected"
                    }
                } catch (error: Exception) {
                    mainHandler.post {
                        remoteStatus = "ATV Remote: ${error.localizedMessage ?: "unavailable"}"
                    }
                }
            }
        }
        stage = "remote"
    }

    OceanBackground(activeGlow = voiceState.state.isActiveOverlayState || companionState.connected) {
        Column(
            Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Top Brand Bar
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Image(
                        painter = painterResource(com.seaflow.shared.R.drawable.ic_seaflow_logo),
                        contentDescription = "SEA FLOW logo",
                        modifier = Modifier.size(38.dp)
                    )
                    Row {
                        Text("SEA ", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = SeaflowColors.TextPrimary)
                        Text("FLOW", color = SeaflowColors.Cyan, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    }
                }
                TextButton(onClick = { haptics.tick(); stage = "settings" }) {
                    Text("Settings", color = SeaflowColors.AquaSoft)
                }
            }

            // Smooth animated screen transitions
            AnimatedContent(
                targetState = stage,
                transitionSpec = {
                    (fadeIn() + slideInHorizontally { it / 6 }) togetherWith
                        (fadeOut() + slideOutHorizontally { -it / 6 })
                },
                modifier = Modifier.weight(1f),
                label = "mobile_stage"
            ) { currentStage ->
                Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    when (currentStage) {
                        "welcome" -> {
                            Column(
                                Modifier.weight(1f).verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(16.dp)
                            ) {
                                Spacer(Modifier.padding(top = 12.dp))
                                Text(
                                    "One voice assistant.\nPhone & TV connected.",
                                    style = MaterialTheme.typography.headlineLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = SeaflowColors.TextPrimary
                                )
                                Text(
                                    "Tap the voice orb or say “Hey SeaFlow” (English or Hinglish) to launch apps, adjust volume, control playback, and sync both screens.",
                                    color = SeaflowColors.TextMuted,
                                    style = MaterialTheme.typography.bodyLarge
                                )
                                GlassCard(modifier = Modifier.fillMaxWidth()) {
                                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                        SetupStep("01", "Open SEA FLOW TV", "Keep your phone and TV on the same Wi-Fi")
                                        SetupStep("02", "Scan QR & confirm code", "Encrypted mTLS pairing with 6-digit match")
                                        SetupStep("03", "Speak naturally", "1-tap Push-to-Talk or “Hey SeaFlow” wake word")
                                    }
                                }
                            }
                            TactileButton(
                                text = "Scan TV Pairing QR Code",
                                onClick = { stage = "qr_scan" },
                                accent = SeaflowColors.Aqua,
                                haptics = haptics,
                                modifier = Modifier.fillMaxWidth()
                            )
                            TactileButton(
                                text = "Discover TVs on Wi-Fi",
                                onClick = { stage = "discover" },
                                filled = false,
                                haptics = haptics,
                                modifier = Modifier.fillMaxWidth()
                            )
                            StgFooter()
                        }

                        "qr_scan" -> {
                            QrScannerScreen(
                                onQrScanned = { raw ->
                                    try {
                                        val parsed = CompanionPairingProtocol.decodeQrPayload(raw)
                                        haptics.wake()
                                        startCompanionPairing(parsed.host, parsed.port, parsed)
                                    } catch (error: Exception) {
                                        haptics.error()
                                        pairingStatus = error.localizedMessage ?: "Invalid SEA FLOW QR code."
                                        stage = "discover"
                                    }
                                },
                                onCancel = { haptics.tick(); stage = if (hasAnySaved) "connected" else "discover" }
                            )
                        }

                        "discover" -> {
                            Text("Connect Your TV", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                            TactileButton(
                                text = "Scan SEA FLOW TV QR Code",
                                onClick = { stage = "qr_scan" },
                                accent = SeaflowColors.Aqua,
                                haptics = haptics,
                                modifier = Modifier.fillMaxWidth()
                            )
                            GlassCard(modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("LOCAL NETWORK DISCOVERY", color = SeaflowColors.Cyan, style = MaterialTheme.typography.labelLarge)
                                    TactileButton(
                                        text = if (scanning) "Searching…" else "Find TVs on Wi-Fi",
                                        onClick = { discovery.start() },
                                        enabled = !scanning,
                                        haptics = haptics,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    if (scanning) {
                                        TactileButton("Stop Search", { discovery.stop() }, Modifier.fillMaxWidth(), filled = false, haptics = haptics)
                                    }
                                    Text(scanStatus, color = SeaflowColors.TextMuted, style = MaterialTheme.typography.bodySmall)
                                    if (pairingStatus.isNotBlank()) {
                                        Text(pairingStatus, color = SeaflowColors.Warning, style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }

                            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(devices, key = { "${it.type.name}:${it.host}:${it.port}" }) { device ->
                                    GlassCard(modifier = Modifier.fillMaxWidth()) {
                                        Row(
                                            Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(Modifier.weight(1f)) {
                                                Text(device.name, style = MaterialTheme.typography.titleMedium, color = SeaflowColors.TextPrimary)
                                                Text(
                                                    "${if (device.type == TvCandidateType.SEAFLOW_COMPANION) "SEA FLOW TV App" else "Android TV Remote v2"} · ${device.host}:${device.port}",
                                                    color = SeaflowColors.TextMuted,
                                                    style = MaterialTheme.typography.bodySmall
                                                )
                                            }
                                            TactileButton(
                                                text = "Pair",
                                                enabled = !pairingBusy,
                                                haptics = haptics,
                                                onClick = {
                                                    if (device.type == TvCandidateType.SEAFLOW_COMPANION) {
                                                        startCompanionPairing(device.host, device.port, null)
                                                    } else {
                                                        startAtvPairing(device.host, device.name)
                                                    }
                                                }
                                            )
                                        }
                                    }
                                }
                            }

                            GlassCard(modifier = Modifier.fillMaxWidth()) {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    TextField(
                                        value = manualHost,
                                        onValueChange = { manualHost = it.take(120) },
                                        modifier = Modifier.fillMaxWidth(),
                                        label = { Text("Manual TV IP address") },
                                        singleLine = true
                                    )
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        TactileButton(
                                            text = "Pair TV App",
                                            enabled = manualHost.isNotBlank() && !pairingBusy,
                                            haptics = haptics,
                                            modifier = Modifier.weight(1f),
                                            onClick = { startCompanionPairing(manualHost.trim(), CompanionConstants.DEFAULT_PORT, null) }
                                        )
                                        TactileButton(
                                            text = "ATV Remote",
                                            enabled = manualHost.isNotBlank() && !pairingBusy,
                                            filled = false,
                                            haptics = haptics,
                                            modifier = Modifier.weight(1f),
                                            onClick = { startAtvPairing(manualHost.trim(), manualHost.trim()) }
                                        )
                                    }
                                }
                            }
                            if (hasAnySaved) {
                                TextButton(onClick = { stage = "connected" }) { Text("Back to paired TVs") }
                            }
                        }

                        "pair_companion_sas" -> {
                            val handle = companionPairingHandle
                            if (handle == null) {
                                stage = "discover"
                            } else {
                                Column(
                                    Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Text("Verify Security Code", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                                    Text(
                                        "Confirm this 6-digit code matches ${handle.tvDeviceName}, then tap Confirm on BOTH devices.",
                                        color = SeaflowColors.TextMuted
                                    )
                                    Surface(
                                        shape = RoundedCornerShape(24.dp),
                                        color = SeaflowColors.ElevatedPanel,
                                        border = BorderStroke(2.dp, SeaflowColors.Cyan)
                                    ) {
                                        Text(
                                            text = CompanionPairingProtocol.formatCodeForDisplay(handle.verificationCode),
                                            style = MaterialTheme.typography.displayMedium,
                                            color = SeaflowColors.Aqua,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier.padding(horizontal = 36.dp, vertical = 24.dp)
                                        )
                                    }
                                    Text(pairingStatus, color = SeaflowColors.AquaSoft, style = MaterialTheme.typography.bodySmall)
                                    TactileButton(
                                        text = if (pairingBusy) "Waiting for TV…" else "Codes Match — Pair TV",
                                        enabled = !pairingBusy,
                                        accent = SeaflowColors.Aqua,
                                        haptics = haptics,
                                        modifier = Modifier.fillMaxWidth(),
                                        onClick = {
                                            pairingBusy = true
                                            pairingStatus = "Waiting for confirmation on your TV…"
                                            executor.execute {
                                                try {
                                                    val peer = handle.confirm()
                                                    mainHandler.post {
                                                        haptics.paired()
                                                        pairingBusy = false
                                                        companionPairingHandle = null
                                                        companionPeers = companionClient.peerStore.listPeers()
                                                        companionClient.connectPinned(peer)
                                                        pairingStatus = "Paired securely with ${peer.deviceName}!"
                                                        stage = "connected"
                                                    }
                                                } catch (error: Exception) {
                                                    mainHandler.post {
                                                        haptics.error()
                                                        pairingBusy = false
                                                        companionPairingHandle = null
                                                        pairingStatus = error.localizedMessage ?: "Pairing failed."
                                                        stage = "discover"
                                                    }
                                                }
                                            }
                                        }
                                    )
                                    TactileButton(
                                        text = "Cancel",
                                        filled = false,
                                        haptics = haptics,
                                        modifier = Modifier.fillMaxWidth(),
                                        onClick = {
                                            handle.cancel()
                                            companionPairingHandle = null
                                            pairingStatus = "Pairing cancelled."
                                            stage = "discover"
                                        }
                                    )
                                }
                            }
                        }

                        "pair_atv" -> {
                            Column(
                                Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically)
                            ) {
                                Text("Verify Android TV Code", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                                Text("Enter the 6-character code displayed on $pendingTvName.", color = SeaflowColors.TextMuted)
                                TextField(
                                    value = atvPin,
                                    onValueChange = { atvPin = it.uppercase().filter { c -> c in "0123456789ABCDEF" }.take(6) },
                                    modifier = Modifier.fillMaxWidth(),
                                    label = { Text("6-character TV code") },
                                    singleLine = true
                                )
                                TactileButton(
                                    text = if (pairingBusy) "Verifying…" else "Pair TV",
                                    enabled = !pairingBusy && atvPin.length == 6,
                                    accent = SeaflowColors.Aqua,
                                    haptics = haptics,
                                    modifier = Modifier.fillMaxWidth(),
                                    onClick = {
                                        val session = atvPairingSession ?: return@TactileButton
                                        val pin = atvPin
                                        pairingBusy = true
                                        pairingStatus = "Verifying code…"
                                        executor.execute {
                                            try {
                                                session.finish(pin)
                                                val encodedCert = Base64.getEncoder().encodeToString(session.serverCertificateDer)
                                                mainHandler.post {
                                                    haptics.paired()
                                                    pairingBusy = false
                                                    atvPairingSession = null
                                                    atvSessionRef.set(null)
                                                    atvSavedName = pendingTvName
                                                    atvSavedHost = pendingTvHost
                                                    atvSavedCert = encodedCert
                                                    preferences.edit()
                                                        .putString("paired_tv_name", pendingTvName)
                                                        .putString("paired_tv_host", pendingTvHost)
                                                        .putString("paired_tv_certificate", encodedCert)
                                                        .apply()
                                                    atvPin = ""
                                                    pairingStatus = "Android TV Remote paired!"
                                                    stage = "connected"
                                                }
                                            } catch (error: Exception) {
                                                mainHandler.post {
                                                    haptics.error()
                                                    pairingBusy = false
                                                    pairingStatus = error.localizedMessage ?: "Pairing failed."
                                                }
                                            }
                                        }
                                    }
                                )
                                Text(pairingStatus, color = SeaflowColors.TextMuted)
                                TextButton(onClick = {
                                    atvPairingSession?.close()
                                    atvPairingSession = null
                                    atvSessionRef.set(null)
                                    stage = "discover"
                                }) { Text("Back to discovery") }
                            }
                        }

                        "connected" -> {
                            Column(
                                Modifier.weight(1f).verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Text("Your Paired TVs", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                                TextField(
                                    value = tvNickname,
                                    onValueChange = { tvNickname = it.take(24) },
                                    modifier = Modifier.fillMaxWidth(),
                                    label = { Text("Wake nickname (default: SeaFlow)") },
                                    singleLine = true
                                )

                                if (companionPeers.isNotEmpty()) {
                                    Text("SEA FLOW TV COMPANION", color = SeaflowColors.Cyan, style = MaterialTheme.typography.labelLarge)
                                    companionPeers.forEach { peer ->
                                        GlassCard(modifier = Modifier.fillMaxWidth()) {
                                            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                                Text(peer.deviceName, style = MaterialTheme.typography.titleMedium, color = SeaflowColors.TextPrimary)
                                                Text(
                                                    "${peer.lastHost}:${peer.lastPort} · FP ${peer.fingerprintSha256.take(12).uppercase()}…",
                                                    color = SeaflowColors.TextDim,
                                                    style = MaterialTheme.typography.labelSmall
                                                )
                                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                    TactileButton(
                                                        text = "Connect & Control",
                                                        accent = SeaflowColors.Aqua,
                                                        haptics = haptics,
                                                        modifier = Modifier.weight(1f),
                                                        onClick = { openUnifiedRemote(peer) }
                                                    )
                                                    TactileButton(
                                                        text = "Revoke",
                                                        filled = false,
                                                        accent = SeaflowColors.Error,
                                                        haptics = haptics,
                                                        onClick = {
                                                            companionClient.revokePeer(peer.deviceId)
                                                            companionPeers = companionClient.peerStore.listPeers()
                                                        }
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }

                                if (!atvSavedHost.isNullOrBlank() && !atvSavedCert.isNullOrBlank()) {
                                    Text("ANDROID TV REMOTE V2", color = SeaflowColors.Cyan, style = MaterialTheme.typography.labelLarge)
                                    GlassCard(modifier = Modifier.fillMaxWidth()) {
                                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Text(atvSavedName ?: "Paired Android TV", style = MaterialTheme.typography.titleMedium, color = SeaflowColors.TextPrimary)
                                            Text(atvSavedHost.orEmpty(), color = SeaflowColors.TextMuted, style = MaterialTheme.typography.bodySmall)
                                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                TactileButton(
                                                    text = "Open Remote",
                                                    haptics = haptics,
                                                    modifier = Modifier.weight(1f),
                                                    onClick = { openUnifiedRemote(companionPeers.firstOrNull()) }
                                                )
                                                TactileButton(
                                                    text = "Forget",
                                                    filled = false,
                                                    accent = SeaflowColors.Error,
                                                    haptics = haptics,
                                                    onClick = {
                                                        CompanionSessionHolder.atvRemoteClient?.close()
                                                        CompanionSessionHolder.atvRemoteClient = null
                                                        atvRemoteClient = null
                                                        preferences.edit()
                                                            .remove("paired_tv_host")
                                                            .remove("paired_tv_name")
                                                            .remove("paired_tv_certificate")
                                                            .apply()
                                                        atvSavedHost = null
                                                        atvSavedName = null
                                                        atvSavedCert = null
                                                    }
                                                )
                                            }
                                        }
                                    }
                                }

                                TactileButton(
                                    text = "Pair TV via QR Code",
                                    accent = SeaflowColors.Aqua,
                                    haptics = haptics,
                                    modifier = Modifier.fillMaxWidth(),
                                    onClick = { stage = "qr_scan" }
                                )
                                TactileButton(
                                    text = "Add Another TV",
                                    filled = false,
                                    haptics = haptics,
                                    modifier = Modifier.fillMaxWidth(),
                                    onClick = { stage = "discover" }
                                )
                                if (companionState.status.isNotBlank()) {
                                    Text(companionState.status, color = SeaflowColors.TextMuted, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                            StgFooter()
                        }

                        "remote" -> {
                            TvRemoteScreen(
                                nickname = tvNickname.ifBlank { VoiceCommandParser.DEFAULT_WAKE_NAME },
                                atvClient = atvRemoteClient,
                                companionClient = companionClient,
                                atvStatus = remoteStatus,
                                tvHost = atvSavedHost.orEmpty(),
                                tvCertificate = atvSavedCert.orEmpty()
                            ) {
                                stage = "connected"
                            }
                        }

                        "settings" -> {
                            Column(
                                Modifier.weight(1f).verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Text("SEA FLOW Settings", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                                GlassCard(modifier = Modifier.fillMaxWidth()) {
                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text("VOICE IDENTITY", color = SeaflowColors.Cyan, style = MaterialTheme.typography.labelLarge)
                                        Text("Wake phrase: “Hey $tvNickname” (also matches “sea flow” / “c flow”)", color = SeaflowColors.TextPrimary)
                                        Text("Voice profile: Male · Deep · Confident · Indian English (en-IN)", color = SeaflowColors.TextMuted, style = MaterialTheme.typography.bodySmall)
                                        Text("Supports English & natural Hinglish commands (e.g. “youtube kholo”, “awaz badhao”, “ruko”, “home jao”).", color = SeaflowColors.AquaSoft, style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                                GlassCard(modifier = Modifier.fillMaxWidth()) {
                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text("RECOGNITION & LOCK SCREEN", color = SeaflowColors.Cyan, style = MaterialTheme.typography.labelLarge)
                                        TactileButton(
                                            text = if (preferOffline) "Prefer offline recognition: ON" else "Prefer offline recognition: OFF",
                                            filled = preferOffline,
                                            haptics = haptics,
                                            modifier = Modifier.fillMaxWidth(),
                                            onClick = {
                                                preferOffline = !preferOffline
                                                preferences.edit().putBoolean("prefer_offline_recognition", preferOffline).apply()
                                            }
                                        )
                                        Text(
                                            "Tap the big mic orb for instant Push-to-Talk without needing a wake word. Continuous wake mode uses a visible Android foreground microphone service.",
                                            color = SeaflowColors.TextDim,
                                            style = MaterialTheme.typography.bodySmall
                                        )
                                    }
                                }
                                TactileButton(
                                    text = "Back",
                                    filled = false,
                                    haptics = haptics,
                                    modifier = Modifier.fillMaxWidth(),
                                    onClick = { stage = if (hasAnySaved) "connected" else "welcome" }
                                )
                            }
                            StgFooter()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SetupStep(number: String, title: String, detail: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(number, color = SeaflowColors.Cyan, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Column {
            Text(title, style = MaterialTheme.typography.titleMedium, color = SeaflowColors.TextPrimary)
            Text(detail, color = SeaflowColors.TextMuted, style = MaterialTheme.typography.bodySmall)
        }
    }
}
