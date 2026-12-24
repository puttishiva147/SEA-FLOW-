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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.seaflow.remote.protocol.CompanionClient
import com.seaflow.remote.protocol.TvPairingClient
import com.seaflow.remote.protocol.TvRemoteClient
import com.seaflow.shared.protocol.CompanionConstants
import com.seaflow.shared.protocol.CompanionPairingProtocol
import com.seaflow.shared.protocol.PairedPeer
import com.seaflow.shared.protocol.PairingQrPayload
import com.seaflow.shared.ui.ConnectionPill
import com.seaflow.shared.ui.GlassCard
import com.seaflow.shared.ui.OceanBackground
import com.seaflow.shared.ui.SeaflowColors
import com.seaflow.shared.ui.SeaflowTheme
import com.seaflow.shared.ui.SeaflowWordmark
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
    val type: TvCandidateType,
    val deviceId: String? = null,
    val fingerprintPrefix: String? = null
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
    private val onUpdate: (String, List<TvCandidate>, Boolean) -> Unit,
    private val onCompanionResolved: (deviceId: String?, fpPrefix: String?, host: String, port: Int) -> Unit
) {
    private val appContext = context.applicationContext
    private val nsd = appContext.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val wifi = appContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private val main = Handler(Looper.getMainLooper())
    private val listeners = mutableListOf<NsdManager.DiscoveryListener>()
    private val found = linkedMapOf<String, TvCandidate>()
    private val resolveQueue = ArrayDeque<Pair<NsdServiceInfo, TvCandidateType>>()
    private var resolving = false
    private var multicastLock: WifiManager.MulticastLock? = null
    private var scanning = false

    private val scanTimeout = Runnable {
        val count = synchronized(found) { found.size }
        finishScan(
            if (count == 0) "No TVs found on Wi-Fi yet (some routers block mDNS). Scan the TV QR code or enter its IP below."
            else "Found $count TV service(s)."
        )
    }

    fun start() {
        stop()
        synchronized(found) { found.clear() }
        synchronized(resolveQueue) {
            resolveQueue.clear()
            resolving = false
        }
        publish("Scanning local Wi-Fi for SEA FLOW TV & Android TV…", true)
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
                enqueueResolve(serviceInfo, candidateType)
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                val count = synchronized(found) {
                    val key = found.entries.firstOrNull {
                        it.value.name == serviceInfo.serviceName && it.value.type == candidateType
                    }?.key
                    if (key != null) found.remove(key)
                    found.size
                }
                publish("Found $count TV service(s).", scanning)
            }

            override fun onDiscoveryStopped(type: String) = Unit
            override fun onStartDiscoveryFailed(type: String, errorCode: Int) {
                main.post { onUpdate("Discovery unavailable (code $errorCode) — use QR or IP.", snapshotFound(), scanning) }
            }
            override fun onStopDiscoveryFailed(type: String, errorCode: Int) = Unit
        }
        listeners += listener
        runCatching { nsd.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener) }
    }

    // Android NsdManager only allows ONE resolveService() call in flight at a time.
    private fun enqueueResolve(serviceInfo: NsdServiceInfo, candidateType: TvCandidateType) {
        val shouldStart: Boolean
        synchronized(resolveQueue) {
            resolveQueue.addLast(serviceInfo to candidateType)
            shouldStart = !resolving
            if (shouldStart) resolving = true
        }
        if (shouldStart) processNextResolve()
    }

    private fun processNextResolve() {
        val next = synchronized(resolveQueue) {
            if (resolveQueue.isEmpty()) {
                resolving = false
                null
            } else {
                resolveQueue.removeFirst()
            }
        } ?: return

        val (serviceInfo, candidateType) = next
        runCatching {
            @Suppress("DEPRECATION")
            nsd.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                    main.postDelayed({ processNextResolve() }, 120L)
                }

                @Suppress("DEPRECATION")
                override fun onServiceResolved(info: NsdServiceInfo) {
                    val address = info.host?.hostAddress
                    if (!address.isNullOrBlank()) {
                        val attrs = info.attributes
                        val devId = attrs?.get("id")?.let { String(it, Charsets.UTF_8) }
                        val fp = attrs?.get("fp")?.let { String(it, Charsets.UTF_8) }
                        val item = TvCandidate(
                            name = attrs?.get("name")?.let { String(it, Charsets.UTF_8) } ?: info.serviceName,
                            host = address,
                            port = info.port,
                            service = info.serviceType,
                            type = candidateType,
                            deviceId = devId,
                            fingerprintPrefix = fp
                        )
                        val count = synchronized(found) {
                            found["${candidateType.name}:$address:${info.port}"] = item
                            found.size
                        }
                        if (candidateType == TvCandidateType.SEAFLOW_COMPANION) {
                            main.post { onCompanionResolved(devId, fp, address, info.port) }
                        }
                        publish("Found $count TV service(s).", scanning)
                    }
                    main.postDelayed({ processNextResolve() }, 60L)
                }
            })
        }.onFailure {
            main.postDelayed({ processNextResolve() }, 120L)
        }
    }

    fun stop() {
        main.removeCallbacks(scanTimeout)
        synchronized(resolveQueue) {
            resolveQueue.clear()
            resolving = false
        }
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

    private fun snapshotFound(): List<TvCandidate> = synchronized(found) { found.values.toList() }

    private fun publish(message: String, active: Boolean) {
        val snapshot = snapshotFound()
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

    var companionPeers by remember { mutableStateOf(companionClient.peerStore.listPeers()) }
    var atvSavedHost by remember { mutableStateOf(preferences.getString("paired_tv_host", null)) }
    var atvSavedName by remember { mutableStateOf(preferences.getString("paired_tv_name", null)) }
    var atvSavedCert by remember { mutableStateOf(preferences.getString("paired_tv_certificate", null)) }
    val hasAnySaved = companionPeers.isNotEmpty() || (!atvSavedHost.isNullOrBlank() && !atvSavedCert.isNullOrBlank())

    var stage by remember { mutableStateOf(if (hasAnySaved) "remote" else "welcome") }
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
    var scanStatus by remember { mutableStateOf("Tap Scan to search your Wi-Fi network") }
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
        TvDiscoveryController(
            context = context,
            onUpdate = { message, results, active ->
                scanStatus = message
                devices = results
                scanning = active
            },
            onCompanionResolved = { devId, fp, host, port ->
                companionClient.updateDiscoveredPeerEndpoint(devId, fp, host, port)
                companionPeers = companionClient.peerStore.listPeers()
            }
        )
    }

    // Auto-restore & reconnect previously paired TV when reopening the app!
    LaunchedEffect(Unit) {
        val lastPeer = companionClient.lastConnectedPeer()
        if (lastPeer != null && !companionClient.isConnected()) {
            companionClient.connectPinned(lastPeer)
            discovery.start() // Also refreshes IP in case DHCP changed it
        }
        val host = atvSavedHost
        val cert = atvSavedCert
        if (CompanionSessionHolder.atvRemoteClient == null && !host.isNullOrBlank() && !cert.isNullOrBlank()) {
            executor.execute {
                runCatching {
                    TvRemoteClient(context.applicationContext, host, Base64.getDecoder().decode(cert)) { msg ->
                        mainHandler.post { remoteStatus = msg }
                    }
                }.onSuccess { client ->
                    mainHandler.post {
                        CompanionSessionHolder.atvRemoteClient = client
                        atvRemoteClient = client
                        remoteStatus = "Connected"
                    }
                }.onFailure { err ->
                    mainHandler.post { remoteStatus = "Offline (${err.localizedMessage ?: "unreachable"})" }
                }
            }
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
        pairingStatus = "Connecting to $host:$port…"
        stage = "pair_connecting"
        executor.execute {
            try {
                val handle = companionClient.beginPairing(host, port, qrPayload)
                mainHandler.post {
                    haptics.wake()
                    companionPairingHandle?.cancel()
                    companionPairingHandle = handle
                    pairingBusy = false
                    pairingStatus = "Verify this 6-digit code matches your TV screen."
                    stage = "pair_companion_sas"
                }
            } catch (error: Exception) {
                mainHandler.post {
                    haptics.error()
                    pairingBusy = false
                    pairingStatus = error.localizedMessage ?: "Could not reach SEA FLOW TV at $host:$port."
                    stage = "discover"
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
        if (CompanionSessionHolder.atvRemoteClient == null && !host.isNullOrBlank() && !cert.isNullOrBlank()) {
            remoteStatus = "Connecting ATV Remote…"
            executor.execute {
                runCatching {
                    TvRemoteClient(context.applicationContext, host, Base64.getDecoder().decode(cert)) { msg ->
                        mainHandler.post { remoteStatus = msg }
                    }
                }.onSuccess { client ->
                    mainHandler.post {
                        haptics.success()
                        CompanionSessionHolder.atvRemoteClient = client
                        atvRemoteClient = client
                        remoteStatus = "Connected"
                    }
                }.onFailure { err ->
                    mainHandler.post { remoteStatus = "Offline (${err.localizedMessage ?: "unreachable"})" }
                }
            }
        }
        stage = "remote"
    }

    OceanBackground(activeGlow = companionState.connected) {
        Column(
            Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Crisp clean-white brand header
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                SeaflowWordmark(darkSurface = false, markSize = 32.dp, fontSizeSp = 19f)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { haptics.tick(); stage = "settings" }) {
                        Text("Settings", color = SeaflowColors.Slate, fontWeight = FontWeight.Medium)
                    }
                }
            }

            AnimatedContent(
                targetState = stage,
                transitionSpec = {
                    (fadeIn() + slideInHorizontally { it / 8 }) togetherWith
                        (fadeOut() + slideOutHorizontally { -it / 8 })
                },
                modifier = Modifier.weight(1f),
                label = "mobile_stage"
            ) { currentStage ->
                Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    when (currentStage) {
                        "welcome" -> {
                            Column(
                                Modifier.weight(1f).verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(18.dp)
                            ) {
                                Spacer(Modifier.padding(top = 14.dp))
                                Text(
                                    "Your television,\nintelligently connected.",
                                    style = MaterialTheme.typography.headlineLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = SeaflowColors.Charcoal
                                )
                                Text(
                                    "Pair securely once with your Android TV. Navigate, type, search, launch installed apps, and control playback from one refined companion.",
                                    color = SeaflowColors.Slate,
                                    style = MaterialTheme.typography.bodyLarge
                                )
                                GlassCard(modifier = Modifier.fillMaxWidth()) {
                                    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                        SetupStep("01", "Open SEA FLOW TV", "Keep both devices on the same Wi-Fi network")
                                        SetupStep("02", "Scan QR & confirm code", "Verified 6-digit mutual-TLS pairing")
                                        SetupStep("03", "Persistent real control", "Auto-reconnects whenever you return")
                                    }
                                }
                            }
                            TactileButton(
                                text = "Scan TV QR Code",
                                accent = SeaflowColors.Charcoal,
                                haptics = haptics,
                                modifier = Modifier.fillMaxWidth(),
                                onClick = { stage = "qr_scan" }
                            )
                            TactileButton(
                                text = "Discover TVs on Wi-Fi",
                                filled = false,
                                accent = SeaflowColors.Teal,
                                haptics = haptics,
                                modifier = Modifier.fillMaxWidth(),
                                onClick = { stage = "discover" }
                            )
                            StgFooter()
                        }

                        "qr_scan" -> {
                            QrScannerScreen(
                                onQrScanned = { raw ->
                                    val parsed = CompanionPairingProtocol.decodeQrPayload(raw)
                                    startCompanionPairing(parsed.host, parsed.port, parsed)
                                },
                                onManualIpSubmit = { ip ->
                                    startCompanionPairing(ip, CompanionConstants.DEFAULT_PORT, null)
                                },
                                onCancel = { haptics.tick(); stage = if (hasAnySaved) "connected" else "welcome" }
                            )
                        }

                        "pair_connecting" -> {
                            Column(
                                Modifier.weight(1f).fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                ConnectionPill(label = "SECURE HANDSHAKE", color = SeaflowColors.Teal)
                                Text("Connecting to TV…", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = SeaflowColors.Charcoal)
                                Text(pairingStatus, color = SeaflowColors.Slate)
                                TactileButton(
                                    text = "Cancel",
                                    filled = false,
                                    accent = SeaflowColors.Slate,
                                    haptics = haptics,
                                    onClick = { stage = "discover" }
                                )
                            }
                        }

                        "discover" -> {
                            Text("Add a Television", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = SeaflowColors.Charcoal)
                            TactileButton(
                                text = "Scan SEA FLOW TV QR Code",
                                accent = SeaflowColors.Charcoal,
                                haptics = haptics,
                                modifier = Modifier.fillMaxWidth(),
                                onClick = { stage = "qr_scan" }
                            )
                            if (pairingStatus.isNotBlank()) {
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(12.dp),
                                    color = SeaflowColors.CoralSoft,
                                    border = BorderStroke(1.dp, SeaflowColors.Coral.copy(alpha = 0.35f))
                                ) {
                                    Text(pairingStatus, color = SeaflowColors.Coral, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(12.dp))
                                }
                            }
                            GlassCard(modifier = Modifier.fillMaxWidth()) {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("WI-FI DISCOVERY", color = SeaflowColors.Teal, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                                    TactileButton(
                                        text = if (scanning) "Scanning…" else "Scan Wi-Fi Network",
                                        enabled = !scanning,
                                        accent = SeaflowColors.Teal,
                                        haptics = haptics,
                                        modifier = Modifier.fillMaxWidth(),
                                        onClick = { discovery.start() }
                                    )
                                    if (scanning) {
                                        TactileButton("Stop", { discovery.stop() }, Modifier.fillMaxWidth(), filled = false, accent = SeaflowColors.Slate, haptics = haptics)
                                    }
                                    Text(scanStatus, color = SeaflowColors.Muted, style = MaterialTheme.typography.bodySmall)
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
                                                Text(device.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = SeaflowColors.Charcoal)
                                                Text(
                                                    "${if (device.type == TvCandidateType.SEAFLOW_COMPANION) "SEA FLOW TV" else "Android TV Remote v2"} · ${device.host}:${device.port}",
                                                    color = SeaflowColors.Muted,
                                                    style = MaterialTheme.typography.bodySmall
                                                )
                                            }
                                            TactileButton(
                                                text = "Pair",
                                                enabled = !pairingBusy,
                                                accent = SeaflowColors.Charcoal,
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
                                    OutlinedTextField(
                                        value = manualHost,
                                        onValueChange = { manualHost = it.take(120) },
                                        modifier = Modifier.fillMaxWidth(),
                                        label = { Text("TV IP address") },
                                        singleLine = true
                                    )
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        TactileButton(
                                            text = "Pair TV App",
                                            enabled = manualHost.isNotBlank() && !pairingBusy,
                                            accent = SeaflowColors.Charcoal,
                                            haptics = haptics,
                                            modifier = Modifier.weight(1f),
                                            onClick = { startCompanionPairing(manualHost.trim(), CompanionConstants.DEFAULT_PORT, null) }
                                        )
                                        TactileButton(
                                            text = "ATV Remote",
                                            enabled = manualHost.isNotBlank() && !pairingBusy,
                                            filled = false,
                                            accent = SeaflowColors.Teal,
                                            haptics = haptics,
                                            modifier = Modifier.weight(1f),
                                            onClick = { startAtvPairing(manualHost.trim(), manualHost.trim()) }
                                        )
                                    }
                                }
                            }
                            if (hasAnySaved) {
                                TextButton(onClick = { stage = "connected" }) { Text("Back to paired TVs", color = SeaflowColors.Slate) }
                            }
                        }

                        "pair_companion_sas" -> {
                            val handle = companionPairingHandle
                            if (handle == null) {
                                stage = "discover"
                            } else {
                                Column(
                                    Modifier.weight(1f).fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    ConnectionPill(label = "STEP 2 · VERIFY CODE", color = SeaflowColors.Teal)
                                    Text("Confirm Pairing Code", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = SeaflowColors.Charcoal)
                                    Text(
                                        "Check that this 6-digit code matches ${handle.tvDeviceName}, then confirm on BOTH screens.",
                                        color = SeaflowColors.Slate
                                    )
                                    Surface(
                                        shape = RoundedCornerShape(24.dp),
                                        color = SeaflowColors.Surface,
                                        shadowElevation = 4.dp,
                                        border = BorderStroke(2.dp, SeaflowColors.Teal)
                                    ) {
                                        Text(
                                            text = CompanionPairingProtocol.formatCodeForDisplay(handle.verificationCode),
                                            style = MaterialTheme.typography.displayMedium,
                                            color = SeaflowColors.Charcoal,
                                            fontWeight = FontWeight.ExtraBold,
                                            modifier = Modifier.padding(horizontal = 36.dp, vertical = 22.dp)
                                        )
                                    }
                                    Text(pairingStatus, color = SeaflowColors.Teal, style = MaterialTheme.typography.bodySmall)
                                    TactileButton(
                                        text = if (pairingBusy) "Waiting for TV confirmation…" else "Codes Match — Confirm Pair",
                                        enabled = !pairingBusy,
                                        accent = SeaflowColors.Emerald,
                                        haptics = haptics,
                                        modifier = Modifier.fillMaxWidth(),
                                        onClick = {
                                            pairingBusy = true
                                            pairingStatus = "Waiting for Confirm Pair on your TV…"
                                            executor.execute {
                                                try {
                                                    val peer = handle.confirm()
                                                    mainHandler.post {
                                                        haptics.paired()
                                                        pairingBusy = false
                                                        companionPairingHandle = null
                                                        companionPeers = companionClient.peerStore.listPeers()
                                                        companionClient.connectPinned(peer)
                                                        pairingStatus = "Paired with ${peer.deviceName}!"
                                                        stage = "remote"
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
                                        accent = SeaflowColors.Coral,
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
                                ConnectionPill(label = "ANDROID TV REMOTE V2", color = SeaflowColors.Teal)
                                Text("Enter TV Code", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = SeaflowColors.Charcoal)
                                Text("Enter the 6-character code displayed on $pendingTvName.", color = SeaflowColors.Slate)
                                OutlinedTextField(
                                    value = atvPin,
                                    onValueChange = { atvPin = it.uppercase().filter { c -> c in "0123456789ABCDEF" }.take(6) },
                                    modifier = Modifier.fillMaxWidth(),
                                    label = { Text("6-character TV code") },
                                    singleLine = true
                                )
                                TactileButton(
                                    text = if (pairingBusy) "Verifying…" else "Pair Android TV",
                                    enabled = !pairingBusy && atvPin.length == 6,
                                    accent = SeaflowColors.Charcoal,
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
                                                    openUnifiedRemote(companionPeers.firstOrNull())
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
                                Text(pairingStatus, color = SeaflowColors.Slate, style = MaterialTheme.typography.bodySmall)
                                TextButton(onClick = {
                                    atvPairingSession?.close()
                                    atvPairingSession = null
                                    atvSessionRef.set(null)
                                    stage = "discover"
                                }) { Text("Back to discovery", color = SeaflowColors.Slate) }
                            }
                        }

                        "connected" -> {
                            Column(
                                Modifier.weight(1f).verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Text("Paired Televisions", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = SeaflowColors.Charcoal)
                                OutlinedTextField(
                                    value = tvNickname,
                                    onValueChange = { tvNickname = it.take(24) },
                                    modifier = Modifier.fillMaxWidth(),
                                    label = { Text("Wake nickname (default: SeaFlow)") },
                                    singleLine = true
                                )

                                if (companionPeers.isNotEmpty()) {
                                    Text("SEA FLOW TV APP", color = SeaflowColors.Teal, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                                    companionPeers.forEach { peer ->
                                        val isLive = companionState.connected && companionState.peerDeviceId == peer.deviceId
                                        GlassCard(modifier = Modifier.fillMaxWidth()) {
                                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                                    Column(Modifier.weight(1f)) {
                                                        Text(peer.deviceName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = SeaflowColors.Charcoal)
                                                        Text("${peer.lastHost}:${peer.lastPort} · ${peer.fingerprintSha256.take(10).uppercase()}", color = SeaflowColors.Muted, style = MaterialTheme.typography.labelSmall)
                                                    }
                                                    ConnectionPill(
                                                        label = if (isLive) "Online" else "Saved",
                                                        color = if (isLive) SeaflowColors.Emerald else SeaflowColors.Slate
                                                    )
                                                }
                                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                    TactileButton(
                                                        text = if (isLive) "Open Remote" else "Reconnect",
                                                        accent = SeaflowColors.Charcoal,
                                                        haptics = haptics,
                                                        modifier = Modifier.weight(1f),
                                                        onClick = { openUnifiedRemote(peer) }
                                                    )
                                                    if (isLive) {
                                                        TactileButton(
                                                            text = "Disconnect",
                                                            filled = false,
                                                            accent = SeaflowColors.Amber,
                                                            haptics = haptics,
                                                            onClick = { companionClient.disconnect() }
                                                        )
                                                    }
                                                    TactileButton(
                                                        text = "Forget",
                                                        filled = false,
                                                        accent = SeaflowColors.Coral,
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
                                    Text("ANDROID TV REMOTE V2", color = SeaflowColors.Teal, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                                    GlassCard(modifier = Modifier.fillMaxWidth()) {
                                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Text(atvSavedName ?: "Paired Android TV", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = SeaflowColors.Charcoal)
                                            Text(atvSavedHost.orEmpty(), color = SeaflowColors.Muted, style = MaterialTheme.typography.bodySmall)
                                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                TactileButton(
                                                    text = "Open Remote",
                                                    accent = SeaflowColors.Charcoal,
                                                    haptics = haptics,
                                                    modifier = Modifier.weight(1f),
                                                    onClick = { openUnifiedRemote(companionPeers.firstOrNull()) }
                                                )
                                                TactileButton(
                                                    text = "Forget",
                                                    filled = false,
                                                    accent = SeaflowColors.Coral,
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
                                    text = "Scan New TV QR Code",
                                    accent = SeaflowColors.Teal,
                                    haptics = haptics,
                                    modifier = Modifier.fillMaxWidth(),
                                    onClick = { stage = "qr_scan" }
                                )
                                TactileButton(
                                    text = "Discover TVs on Wi-Fi",
                                    filled = false,
                                    accent = SeaflowColors.Charcoal,
                                    haptics = haptics,
                                    modifier = Modifier.fillMaxWidth(),
                                    onClick = { stage = "discover" }
                                )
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
                                tvCertificate = atvSavedCert.orEmpty(),
                                onBackToTvs = { stage = "connected" }
                            )
                        }

                        "settings" -> {
                            Column(
                                Modifier.weight(1f).verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Text("Settings", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = SeaflowColors.Charcoal)
                                GlassCard(modifier = Modifier.fillMaxWidth()) {
                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text("VOICE ASSISTANT", color = SeaflowColors.Teal, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                                        Text("Wake phrase: “Hey $tvNickname”", color = SeaflowColors.Charcoal, fontWeight = FontWeight.Medium)
                                        Text("Voice identity: Male · Deep · Confident · Indian English (en-IN)", color = SeaflowColors.Slate, style = MaterialTheme.typography.bodySmall)
                                        TactileButton(
                                            text = if (preferOffline) "Prefer offline recognition: ON" else "Prefer offline recognition: OFF",
                                            filled = preferOffline,
                                            accent = SeaflowColors.Teal,
                                            haptics = haptics,
                                            modifier = Modifier.fillMaxWidth(),
                                            onClick = {
                                                preferOffline = !preferOffline
                                                preferences.edit().putBoolean("prefer_offline_recognition", preferOffline).apply()
                                            }
                                        )
                                    }
                                }
                                GlassCard(modifier = Modifier.fillMaxWidth()) {
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text("SECURITY & PERSISTENCE", color = SeaflowColors.Teal, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                                        Text("Paired TVs are pinned with SHA-256 certificate fingerprints inside SharedPreferences while private keys remain in AndroidKeyStore.", color = SeaflowColors.Slate, style = MaterialTheme.typography.bodySmall)
                                        Text("Closing the app preserves your paired TVs and auto-reconnects on launch.", color = SeaflowColors.Slate, style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                                TactileButton(
                                    text = "Back",
                                    filled = false,
                                    accent = SeaflowColors.Charcoal,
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
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.Top) {
        Text(number, color = SeaflowColors.Teal, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Column {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = SeaflowColors.Charcoal)
            Text(detail, color = SeaflowColors.Slate, style = MaterialTheme.typography.bodySmall)
        }
    }
}
