package com.seaflow.remote

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.seaflow.remote.protocol.CompanionClient
import com.seaflow.remote.protocol.TvRemoteClient
import com.seaflow.shared.protocol.MediaAction
import com.seaflow.shared.protocol.MicSource
import com.seaflow.shared.protocol.VolumeAction
import com.seaflow.shared.ui.CircularDpad
import com.seaflow.shared.ui.ConnectionPill
import com.seaflow.shared.ui.GlassAssistantPanel
import com.seaflow.shared.ui.GlassCard
import com.seaflow.shared.ui.SeaflowColors
import com.seaflow.shared.ui.StgFooter
import com.seaflow.shared.ui.TactileButton
import com.seaflow.shared.ui.VoiceOrbButton
import com.seaflow.shared.ui.rememberSeaflowHaptics
import com.seaflow.shared.voice.VoiceCommandParser

private enum class RemoteTab(val label: String) {
    REMOTE("Remote"),
    APPS("Apps"),
    ASSISTANT("Assistant"),
    INFO("Status")
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TvRemoteScreen(
    nickname: String,
    atvClient: TvRemoteClient?,
    companionClient: CompanionClient,
    atvStatus: String,
    tvHost: String,
    tvCertificate: String,
    onBackToTvs: () -> Unit
) {
    val context = LocalContext.current
    val haptics = rememberSeaflowHaptics()
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val companionState by companionClient.state.collectAsState()
    val voiceSnapshot by VoiceListeningService.snapshot.collectAsState()
    val wakeModeOn by VoiceListeningService.wakeMode.collectAsState()

    var activeTab by remember { mutableStateOf(RemoteTab.REMOTE) }
    var atvFeedback by remember { mutableStateOf("") }
    var atvFeedbackOk by remember { mutableStateOf(true) }
    var pendingVoiceAction by remember { mutableStateOf<String?>(null) }
    var appFilter by remember { mutableStateOf("") }
    var tvText by remember { mutableStateOf("") }
    var tvSearch by remember { mutableStateOf("") }
    var quickCommand by remember { mutableStateOf("") }
    val activityLog = remember { mutableStateListOf<String>() }

    val atvConnected = atvClient?.isConnected() == true
    val anyConnected = companionState.connected || atvConnected

    fun log(line: String) {
        activityLog.add(0, line)
        while (activityLog.size > 16) activityLog.removeAt(activityLog.lastIndex)
    }

    fun showAtvFeedback(ok: Boolean, message: String) {
        atvFeedbackOk = ok
        atvFeedback = if (ok) "✓ $message" else "✗ $message"
        log(atvFeedback)
        if (ok) haptics.tick() else haptics.error()
    }

    fun voiceServiceIntent(action: String? = null) = Intent(context, VoiceListeningService::class.java).apply {
        if (action != null) this.action = action
        putExtra(VoiceListeningService.EXTRA_HOST, tvHost)
        putExtra(VoiceListeningService.EXTRA_CERT, tvCertificate)
        putExtra(VoiceListeningService.EXTRA_NICKNAME, nickname)
        val prefs = context.getSharedPreferences("seaflow_tv_pairing", Context.MODE_PRIVATE)
        putExtra(VoiceListeningService.EXTRA_LANGUAGE, "en-IN")
        putExtra(VoiceListeningService.EXTRA_PREFER_OFFLINE, prefs.getBoolean("prefer_offline_recognition", false))
    }

    val micPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            val action = pendingVoiceAction ?: VoiceListeningService.ACTION_PUSH_TO_TALK
            pendingVoiceAction = null
            ContextCompat.startForegroundService(context, voiceServiceIntent(action))
        } else {
            pendingVoiceAction = null
            showAtvFeedback(false, "Microphone permission denied")
        }
    }

    fun triggerVoiceAction(action: String) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            ContextCompat.startForegroundService(context, voiceServiceIntent(action))
        } else {
            pendingVoiceAction = action
            micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    // Real command routing — NEVER fakes success before TV acknowledges!
    fun sendKey(label: String, keyCode: Int) {
        when {
            atvConnected && atvClient != null -> {
                atvClient.press(keyCode) { ok, err ->
                    mainHandler.post {
                        if (ok) {
                            showAtvFeedback(true, "$label sent via ATV Remote")
                        } else if (companionState.connected) {
                            companionClient.pressKey(keyCode, label)
                        } else {
                            showAtvFeedback(false, err ?: "$label failed")
                        }
                    }
                }
            }
            companionState.connected -> companionClient.pressKey(keyCode, label)
            else -> showAtvFeedback(false, "TV is disconnected")
        }
    }

    fun sendVolume(action: VolumeAction, label: String, atvKey: Int) {
        when {
            companionState.connected -> companionClient.volumeAction(action)
            atvConnected && atvClient != null -> {
                atvClient.press(atvKey) { ok, err ->
                    mainHandler.post { showAtvFeedback(ok, if (ok) label else err ?: "$label failed") }
                }
            }
            else -> showAtvFeedback(false, "TV is disconnected")
        }
    }

    fun sendMedia(action: MediaAction, label: String) {
        when {
            companionState.connected -> companionClient.mediaAction(action)
            atvConnected && atvClient != null -> {
                atvClient.press(VoiceCommandParser.KEY_MEDIA_PLAY_PAUSE) { ok, err ->
                    mainHandler.post { showAtvFeedback(ok, if (ok) "Play / Pause" else err ?: "Media failed") }
                }
            }
            else -> showAtvFeedback(false, "TV is disconnected")
        }
    }

    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                val value = intent?.getStringExtra(VoiceListeningService.EXTRA_TEXT).orEmpty()
                when (intent?.action) {
                    VoiceListeningService.ACTION_HEARD -> log("Heard: “$value”")
                    VoiceListeningService.ACTION_ERROR -> showAtvFeedback(false, value)
                    VoiceListeningService.ACTION_UNDERSTOOD -> log("Command: $value")
                    VoiceListeningService.ACTION_ACTION -> log(value)
                    VoiceListeningService.ACTION_UNMAPPED -> log(value)
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(VoiceListeningService.ACTION_HEARD)
            addAction(VoiceListeningService.ACTION_ERROR)
            addAction(VoiceListeningService.ACTION_UNDERSTOOD)
            addAction(VoiceListeningService.ACTION_ACTION)
            addAction(VoiceListeningService.ACTION_UNMAPPED)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            context.registerReceiver(receiver, filter)
        }
        onDispose { runCatching { context.unregisterReceiver(receiver) } }
    }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // Real connection status bar (NEVER shows Connected when offline!)
        GlassCard(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = 16.dp,
            elevation = 1.dp,
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)
        ) {
            Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = companionState.peerName.ifBlank { nickname },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = SeaflowColors.Charcoal,
                        modifier = Modifier.weight(1f)
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        ConnectionPill(
                            label = when {
                                companionState.connected && companionState.pingMs != null -> "TV · ${companionState.pingMs}ms"
                                companionState.connected -> "TV · Online"
                                companionState.connecting -> "Connecting…"
                                else -> "TV · Offline"
                            },
                            color = when {
                                companionState.connected -> SeaflowColors.Emerald
                                companionState.connecting -> SeaflowColors.Amber
                                else -> SeaflowColors.Coral
                            }
                        )
                        if (atvConnected) {
                            ConnectionPill(label = "ATV", color = SeaflowColors.Teal)
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TactileButton(
                        text = "Speak Command",
                        filled = true,
                        accent = SeaflowColors.Coral,
                        fontSizeSp = 12f,
                        minHeight = 36.dp,
                        haptics = haptics,
                        modifier = Modifier.weight(1f),
                        onClick = { triggerVoiceAction(VoiceListeningService.ACTION_PUSH_TO_TALK) }
                    )
                    TactileButton(
                        text = if (companionState.connected) "Disconnect" else "Reconnect",
                        filled = !companionState.connected,
                        accent = if (companionState.connected) SeaflowColors.Slate else SeaflowColors.Teal,
                        fontSizeSp = 12f,
                        minHeight = 36.dp,
                        haptics = haptics,
                        onClick = {
                            if (companionState.connected) {
                                companionClient.disconnect()
                            } else {
                                companionClient.reconnectNow()
                            }
                        }
                    )
                    TactileButton(
                        text = "TVs",
                        filled = false,
                        accent = SeaflowColors.Charcoal,
                        fontSizeSp = 12f,
                        minHeight = 36.dp,
                        haptics = haptics,
                        onClick = onBackToTvs
                    )
                }
            }
        }

        // Real TV acknowledgement strip
        val statusText = when {
            companionState.lastActionStatus.isNotBlank() ->
                when {
                    companionState.lastActionPending -> "◌ ${companionState.lastActionStatus}"
                    companionState.lastActionOk -> "✓ ${companionState.lastActionStatus}"
                    else -> "⚠ ${companionState.lastActionStatus}"
                }
            atvFeedback.isNotBlank() -> atvFeedback
            else -> null
        }
        if (statusText != null) {
            val statusColor = when {
                companionState.lastActionPending -> SeaflowColors.Amber
                companionState.lastActionStatus.isNotBlank() -> if (companionState.lastActionOk) SeaflowColors.Emerald else SeaflowColors.Coral
                else -> if (atvFeedbackOk) SeaflowColors.Emerald else SeaflowColors.Coral
            }
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = statusColor.copy(alpha = 0.09f),
                border = BorderStroke(1.dp, statusColor.copy(alpha = 0.3f))
            ) {
                Text(
                    text = statusText,
                    color = statusColor,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                )
            }
        }

        // Tab content
        AnimatedContent(
            targetState = activeTab,
            transitionSpec = { fadeIn() togetherWith fadeOut() },
            modifier = Modifier.weight(1f),
            label = "remote_tabs"
        ) { tab ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                when (tab) {
                    RemoteTab.REMOTE -> {
                        // Tactile D-Pad Card
                        GlassCard(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                CircularDpad(
                                    enabled = anyConnected,
                                    haptics = haptics,
                                    onUp = { sendKey("Up", VoiceCommandParser.KEY_DPAD_UP) },
                                    onDown = { sendKey("Down", VoiceCommandParser.KEY_DPAD_DOWN) },
                                    onLeft = { sendKey("Left", VoiceCommandParser.KEY_DPAD_LEFT) },
                                    onRight = { sendKey("Right", VoiceCommandParser.KEY_DPAD_RIGHT) },
                                    onOk = { sendKey("Select", VoiceCommandParser.KEY_DPAD_CENTER) }
                                )
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    TactileButton("↩  Back", { sendKey("Back", VoiceCommandParser.KEY_BACK) }, Modifier.weight(1f), enabled = anyConnected, filled = false, haptics = haptics)
                                    TactileButton("⌂  Home", { sendKey("Home", VoiceCommandParser.KEY_HOME) }, Modifier.weight(1f), enabled = anyConnected, filled = false, haptics = haptics)
                                    TactileButton("☰  Menu", { sendKey("Menu", VoiceCommandParser.KEY_MENU) }, Modifier.weight(1f), enabled = anyConnected, filled = false, haptics = haptics)
                                }
                            }
                        }

                        // Volume + Channel controls
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            GlassCard(modifier = Modifier.weight(1.3f), contentPadding = PaddingValues(12.dp)) {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text("VOLUME", color = SeaflowColors.Muted, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        TactileButton("−", { sendVolume(VolumeAction.DOWN, "Volume down", VoiceCommandParser.KEY_VOLUME_DOWN) }, Modifier.weight(1f), enabled = anyConnected, filled = false, haptics = haptics, fontSizeSp = 18f)
                                        TactileButton("Mute", { sendVolume(VolumeAction.MUTE, "Mute", VoiceCommandParser.KEY_VOLUME_MUTE) }, Modifier.weight(1.2f), enabled = anyConnected, filled = false, accent = SeaflowColors.Amber, haptics = haptics, fontSizeSp = 12f)
                                        TactileButton("+", { sendVolume(VolumeAction.UP, "Volume up", VoiceCommandParser.KEY_VOLUME_UP) }, Modifier.weight(1f), enabled = anyConnected, accent = SeaflowColors.Charcoal, haptics = haptics, fontSizeSp = 18f)
                                    }
                                }
                            }
                            GlassCard(modifier = Modifier.weight(0.9f), contentPadding = PaddingValues(12.dp)) {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text("CHANNEL", color = SeaflowColors.Muted, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        TactileButton("−", { sendKey("Channel −", VoiceCommandParser.KEY_CHANNEL_DOWN) }, Modifier.weight(1f), enabled = anyConnected, filled = false, haptics = haptics, fontSizeSp = 18f)
                                        TactileButton("+", { sendKey("Channel +", VoiceCommandParser.KEY_CHANNEL_UP) }, Modifier.weight(1f), enabled = anyConnected, filled = false, haptics = haptics, fontSizeSp = 18f)
                                    }
                                }
                            }
                        }

                        // Media playback transport
                        GlassCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(12.dp)) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("MEDIA PLAYBACK", color = SeaflowColors.Muted, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    TactileButton("⏮", { sendMedia(MediaAction.PREVIOUS, "Previous") }, Modifier.weight(1f), enabled = anyConnected, filled = false, haptics = haptics)
                                    TactileButton("⏪", { sendMedia(MediaAction.REWIND, "Rewind") }, Modifier.weight(1f), enabled = anyConnected, filled = false, haptics = haptics)
                                    TactileButton("⏯", { sendMedia(MediaAction.PLAY_PAUSE, "Play / Pause") }, Modifier.weight(1.3f), enabled = anyConnected, accent = SeaflowColors.Teal, haptics = haptics)
                                    TactileButton("⏩", { sendMedia(MediaAction.FAST_FORWARD, "Fast Forward") }, Modifier.weight(1f), enabled = anyConnected, filled = false, haptics = haptics)
                                    TactileButton("⏭", { sendMedia(MediaAction.NEXT, "Next") }, Modifier.weight(1f), enabled = anyConnected, filled = false, haptics = haptics)
                                }
                            }
                        }

                        // Real TV Keyboard & Search input
                        GlassCard(modifier = Modifier.fillMaxWidth()) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("KEYBOARD & SEARCH", color = SeaflowColors.Muted, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    OutlinedTextField(
                                        value = tvText,
                                        onValueChange = { tvText = it },
                                        modifier = Modifier.weight(1f),
                                        label = { Text("Type into TV field") },
                                        singleLine = true
                                    )
                                    TactileButton(
                                        text = "Send",
                                        enabled = tvText.isNotBlank() && anyConnected,
                                        haptics = haptics,
                                        onClick = {
                                            val txt = tvText
                                            tvText = ""
                                            when {
                                                atvConnected && atvClient != null -> atvClient.sendText(txt) { ok, err ->
                                                    mainHandler.post { showAtvFeedback(ok, if (ok) "Text entered" else err ?: "Text failed") }
                                                }
                                                companionState.connected -> companionClient.sendText(txt)
                                            }
                                        }
                                    )
                                }
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    OutlinedTextField(
                                        value = tvSearch,
                                        onValueChange = { tvSearch = it },
                                        modifier = Modifier.weight(1f),
                                        label = { Text("Search on TV") },
                                        singleLine = true
                                    )
                                    TactileButton(
                                        text = "Search",
                                        enabled = tvSearch.isNotBlank() && anyConnected,
                                        accent = SeaflowColors.Teal,
                                        haptics = haptics,
                                        onClick = {
                                            val q = tvSearch.trim()
                                            tvSearch = ""
                                            if (companionState.connected) companionClient.searchOnTv(q)
                                            else if (atvConnected && atvClient != null) {
                                                val encoded = java.net.URLEncoder.encode(q, "UTF-8")
                                                atvClient.launchAppLink("https://www.google.com/search?q=$encoded") { ok, err ->
                                                    mainHandler.post { showAtvFeedback(ok, if (ok) "Searching '$q'" else err ?: "Search failed") }
                                                }
                                            }
                                        }
                                    )
                                }
                            }
                        }

                        TactileButton(
                            text = "⏻  TV Power",
                            onClick = { sendKey("Power", VoiceCommandParser.KEY_TV_POWER) },
                            enabled = anyConnected,
                            filled = false,
                            accent = SeaflowColors.Coral,
                            haptics = haptics,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    RemoteTab.APPS -> {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Installed TV Apps", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = SeaflowColors.Charcoal)
                            TactileButton(
                                text = "Refresh",
                                filled = false,
                                enabled = companionState.connected,
                                fontSizeSp = 12f,
                                haptics = haptics,
                                onClick = { companionClient.refreshAppList() }
                            )
                        }
                        if (!companionState.connected) {
                            GlassCard(modifier = Modifier.fillMaxWidth()) {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("Connect SEA FLOW TV to load real installed apps", style = MaterialTheme.typography.titleSmall, color = SeaflowColors.Charcoal)
                                    Text(
                                        "SEA FLOW no longer shows fake hardcoded app buttons. Once paired and connected to the SEA FLOW TV app, your TV's actual installed applications appear here.",
                                        color = SeaflowColors.Slate,
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                    TactileButton(
                                        text = "Reconnect TV App",
                                        accent = SeaflowColors.Teal,
                                        haptics = haptics,
                                        onClick = { companionClient.reconnectNow() }
                                    )
                                }
                            }
                        } else {
                            OutlinedTextField(
                                value = appFilter,
                                onValueChange = { appFilter = it },
                                modifier = Modifier.fillMaxWidth(),
                                label = { Text("Filter installed TV apps (${companionState.installedApps.size})") },
                                singleLine = true
                            )
                            val filtered = companionState.installedApps.filter {
                                appFilter.isBlank() || it.label.contains(appFilter, ignoreCase = true) ||
                                    it.packageName.contains(appFilter, ignoreCase = true)
                            }
                            if (filtered.isEmpty()) {
                                Text("No matching apps returned by TV yet. Tap Refresh.", color = SeaflowColors.Muted, style = MaterialTheme.typography.bodySmall)
                            } else {
                                filtered.forEach { app ->
                                    GlassCard(
                                        modifier = Modifier.fillMaxWidth(),
                                        elevation = 1.dp,
                                        contentPadding = PaddingValues(12.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(app.label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = SeaflowColors.Charcoal)
                                                Text(app.packageName, style = MaterialTheme.typography.labelSmall, color = SeaflowColors.Muted)
                                            }
                                            TactileButton(
                                                text = "Open",
                                                accent = SeaflowColors.Charcoal,
                                                fontSizeSp = 12f,
                                                haptics = haptics,
                                                onClick = { companionClient.launchApp(app.packageName) }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    RemoteTab.ASSISTANT -> {
                        GlassAssistantPanel(
                            snapshot = voiceSnapshot,
                            syncConnected = companionState.connected,
                            wakePhrase = "Hey $nickname"
                        )
                        GlassCard(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                VoiceOrbButton(
                                    state = voiceSnapshot.state,
                                    audioLevel = voiceSnapshot.audioLevel,
                                    wakeModeOn = wakeModeOn,
                                    haptics = haptics,
                                    onClick = { triggerVoiceAction(VoiceListeningService.ACTION_PUSH_TO_TALK) }
                                )
                                Text("Tap to speak any command (English or Hinglish)", color = SeaflowColors.Slate, style = MaterialTheme.typography.bodySmall)
                                TactileButton(
                                    text = if (wakeModeOn) "“Hey $nickname” Wake Mode: ON" else "Enable “Hey $nickname” Wake Mode",
                                    filled = wakeModeOn,
                                    accent = if (wakeModeOn) SeaflowColors.Teal else SeaflowColors.Charcoal,
                                    haptics = haptics,
                                    modifier = Modifier.fillMaxWidth(),
                                    onClick = {
                                        if (wakeModeOn) {
                                            context.startService(Intent(context, VoiceListeningService::class.java).setAction(VoiceListeningService.ACTION_STOP_WAKE_MODE))
                                        } else {
                                            triggerVoiceAction(VoiceListeningService.ACTION_START_WAKE_MODE)
                                        }
                                    }
                                )
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    listOf(
                                        MicSource.PHONE to "Phone",
                                        MicSource.TV to "TV",
                                        MicSource.AUTO to "Auto",
                                        MicSource.MUTED to "Mute"
                                    ).forEach { (source, label) ->
                                        val selected = voiceSnapshot.activeMic == source
                                        TactileButton(
                                            text = label,
                                            filled = selected,
                                            accent = if (source == MicSource.MUTED) SeaflowColors.Coral else SeaflowColors.Teal,
                                            fontSizeSp = 12f,
                                            haptics = haptics,
                                            modifier = Modifier.weight(1f),
                                            onClick = {
                                                context.startService(
                                                    Intent(context, VoiceListeningService::class.java)
                                                        .setAction(VoiceListeningService.ACTION_SELECT_MIC)
                                                        .putExtra(VoiceListeningService.EXTRA_MIC_SOURCE, source.name)
                                                )
                                                companionClient.selectMic(source, source == MicSource.MUTED)
                                            }
                                        )
                                    }
                                }
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    OutlinedTextField(
                                        value = quickCommand,
                                        onValueChange = { quickCommand = it },
                                        modifier = Modifier.weight(1f),
                                        label = { Text("Type command") },
                                        singleLine = true
                                    )
                                    TactileButton(
                                        text = "Run",
                                        enabled = quickCommand.isNotBlank(),
                                        haptics = haptics,
                                        onClick = {
                                            val cmd = quickCommand.trim()
                                            quickCommand = ""
                                            ContextCompat.startForegroundService(
                                                context,
                                                voiceServiceIntent(VoiceListeningService.ACTION_TRIGGER_PROMPT)
                                                    .putExtra(VoiceListeningService.EXTRA_TEXT, cmd)
                                            )
                                        }
                                    )
                                }
                            }
                        }
                        if (activityLog.isNotEmpty()) {
                            GlassCard(modifier = Modifier.fillMaxWidth()) {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text("RECENT ACTIVITY", color = SeaflowColors.Muted, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                                    activityLog.take(8).forEach {
                                        Text(it, color = SeaflowColors.Slate, style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                        }
                    }

                    RemoteTab.INFO -> {
                        Text("Real TV Capabilities", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = SeaflowColors.Charcoal)
                        val caps = companionState.capabilities
                        GlassCard(modifier = Modifier.fillMaxWidth()) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                CapabilityRow("TV Companion Link", companionState.connected, if (companionState.connected) "mTLS · ${companionState.pingMs ?: "–"}ms" else "Offline")
                                CapabilityRow("Android TV Remote v2", atvConnected, if (atvConnected) "Active" else "Not connected")
                                CapabilityRow("D-Pad / Back / Menu", caps.navigation || atvConnected, if (atvConnected) "ATV Remote v2" else if (caps.accessibilityEnabled) "TV Accessibility" else "Enable A11y / ATV Remote")
                                CapabilityRow("Home", caps.home || atvConnected, "Supported")
                                CapabilityRow("Volume & Mute", caps.volume || atvConnected, "AudioManager")
                                CapabilityRow("Media Playback", caps.media || atvConnected, "Media Key Events")
                                CapabilityRow("Installed App Launch", companionState.connected, if (companionState.connected) "${companionState.installedApps.size} apps" else "Connect TV App")
                                CapabilityRow("Text Input", caps.textInput || atvConnected, if (atvConnected || caps.textInput) "Supported" else "Needs A11y / ATV Remote")
                                CapabilityRow("TV Overlay (Bg Launch)", caps.overlayAllowed, if (caps.overlayAllowed) "Granted" else "Grant on TV")
                                CapabilityRow("TV Power & Channels", atvConnected, if (atvConnected) "Hardware varies" else "Needs ATV Remote v2")
                            }
                        }
                        if (companionState.connected) {
                            TactileButton(
                                text = "Ping TV Now",
                                filled = false,
                                accent = SeaflowColors.Teal,
                                haptics = haptics,
                                modifier = Modifier.fillMaxWidth(),
                                onClick = { companionClient.sendPingNow() }
                            )
                        }
                        Text("ATV Status: $atvStatus", color = SeaflowColors.Muted, style = MaterialTheme.typography.labelSmall)
                        StgFooter()
                    }
                }
            }
        }

        // Clean white modern bottom navigation bar
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            color = SeaflowColors.Surface,
            shadowElevation = 6.dp,
            border = BorderStroke(1.dp, SeaflowColors.Border)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(6.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                RemoteTab.entries.forEach { tab ->
                    val selected = activeTab == tab
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(12.dp))
                            .clickable {
                                haptics.tick()
                                activeTab = tab
                            },
                        color = if (selected) SeaflowColors.Charcoal else Color.Transparent,
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text(
                            text = tab.label,
                            color = if (selected) Color.White else SeaflowColors.Slate,
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            modifier = Modifier.padding(vertical = 10.dp).fillMaxWidth(),
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CapabilityRow(label: String, supported: Boolean, detail: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = SeaflowColors.Charcoal, fontWeight = FontWeight.Medium)
        ConnectionPill(
            label = detail,
            color = if (supported) SeaflowColors.Emerald else SeaflowColors.Amber
        )
    }
}
