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
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TvRemoteScreen(
    nickname: String,
    atvClient: TvRemoteClient?,
    companionClient: CompanionClient,
    atvStatus: String,
    tvHost: String,
    tvCertificate: String,
    onDisconnect: () -> Unit
) {
    val context = LocalContext.current
    val haptics = rememberSeaflowHaptics()
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val companionState by companionClient.state.collectAsState()
    val voiceSnapshot by VoiceListeningService.snapshot.collectAsState()
    val wakeModeOn by VoiceListeningService.wakeMode.collectAsState()

    var commandStatus by remember { mutableStateOf("Ready — tap mic orb or any control") }
    var lastOk by remember { mutableStateOf(true) }
    var pendingVoiceAction by remember { mutableStateOf<String?>(null) }
    var website by remember { mutableStateOf("") }
    var tvText by remember { mutableStateOf("") }
    var quickCommand by remember { mutableStateOf("") }
    val activityLog = remember { mutableStateListOf<String>() }

    fun log(line: String) {
        activityLog.add(0, line)
        while (activityLog.size > 16) activityLog.removeAt(activityLog.lastIndex)
    }

    fun showFeedback(ok: Boolean, message: String) {
        lastOk = ok
        commandStatus = if (ok) "✓ $message" else "✗ $message"
        log(if (ok) "OK  ·  $message" else "ERR ·  $message")
        if (ok) haptics.tick() else haptics.error()
    }

    fun voiceServiceIntent(action: String? = null) = Intent(context, VoiceListeningService::class.java).apply {
        if (action != null) this.action = action
        putExtra(VoiceListeningService.EXTRA_HOST, tvHost)
        putExtra(VoiceListeningService.EXTRA_CERT, tvCertificate)
        putExtra(VoiceListeningService.EXTRA_NICKNAME, nickname)
        val prefs = context.getSharedPreferences("seaflow_tv_pairing", Context.MODE_PRIVATE)
        putExtra(VoiceListeningService.EXTRA_LANGUAGE, "en-IN")
        putExtra(
            VoiceListeningService.EXTRA_PREFER_OFFLINE,
            prefs.getBoolean("prefer_offline_recognition", false)
        )
    }

    val micPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            val action = pendingVoiceAction ?: VoiceListeningService.ACTION_PUSH_TO_TALK
            pendingVoiceAction = null
            ContextCompat.startForegroundService(context, voiceServiceIntent(action))
            showFeedback(true, if (action == VoiceListeningService.ACTION_PUSH_TO_TALK) "Speak your command…" else "Wake mode ON")
        } else {
            pendingVoiceAction = null
            showFeedback(false, "Microphone permission denied")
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

    fun runKey(label: String, keyCode: Int) {
        if (atvClient != null && atvClient.isConnected()) {
            atvClient.press(keyCode) { ok, err ->
                mainHandler.post {
                    if (ok) {
                        showFeedback(true, label)
                    } else if (companionState.connected) {
                        companionClient.pressKey(keyCode)
                        showFeedback(true, "$label (TV App)")
                    } else {
                        showFeedback(false, err ?: "$label failed")
                    }
                }
            }
        } else if (companionState.connected) {
            companionClient.pressKey(keyCode)
            showFeedback(true, "$label (TV App)")
        } else {
            showFeedback(false, "Connect to your TV first")
        }
    }

    fun runVolume(action: VolumeAction, label: String, atvKey: Int) {
        if (companionState.connected) {
            companionClient.volumeAction(action)
            showFeedback(true, label)
        } else if (atvClient != null && atvClient.isConnected()) {
            atvClient.press(atvKey) { ok, err ->
                mainHandler.post { showFeedback(ok, if (ok) label else err ?: "$label failed") }
            }
        } else {
            showFeedback(false, "Connect to your TV first")
        }
    }

    fun runMedia(action: MediaAction, label: String) {
        if (companionState.connected) {
            companionClient.mediaAction(action)
            showFeedback(true, label)
        } else if (atvClient != null && atvClient.isConnected()) {
            atvClient.press(VoiceCommandParser.KEY_MEDIA_PLAY_PAUSE) { ok, err ->
                mainHandler.post { showFeedback(ok, if (ok) "Play / Pause" else err ?: "Media failed") }
            }
        } else {
            showFeedback(false, "Connect to your TV first")
        }
    }

    fun runLaunchApp(name: String, fallbackUrl: String) {
        if (companionState.connected) {
            companionClient.launchApp(name, fallbackUrl)
            showFeedback(true, "Opening $name")
        } else if (atvClient != null && atvClient.isConnected()) {
            atvClient.launchAppLink(fallbackUrl) { ok, err ->
                mainHandler.post { showFeedback(ok, if (ok) "Opened $name" else err ?: "Launch failed") }
            }
        } else {
            showFeedback(false, "Connect to your TV first")
        }
    }

    fun runUrl(rawUrl: String) {
        val url = rawUrl.trim().let { if (it.startsWith("http://") || it.startsWith("https://")) it else "https://$it" }
        if (companionState.connected) {
            companionClient.launchUrl(url)
            showFeedback(true, "Opening $url")
        } else if (atvClient != null && atvClient.isConnected()) {
            atvClient.launchAppLink(url) { ok, err ->
                mainHandler.post { showFeedback(ok, if (ok) "Opened $url" else err ?: "URL failed") }
            }
        } else {
            showFeedback(false, "Connect to your TV first")
        }
    }

    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                val value = intent?.getStringExtra(VoiceListeningService.EXTRA_TEXT).orEmpty()
                when (intent?.action) {
                    VoiceListeningService.ACTION_HEARD -> log("HEARD · “$value”")
                    VoiceListeningService.ACTION_STATE -> { commandStatus = value; lastOk = true }
                    VoiceListeningService.ACTION_ERROR -> { commandStatus = "✗ $value"; lastOk = false; log("ERR · $value") }
                    VoiceListeningService.ACTION_UNDERSTOOD -> log("CMD · $value")
                    VoiceListeningService.ACTION_ACTION -> { commandStatus = value; lastOk = true; log("ACT · $value") }
                    VoiceListeningService.ACTION_UNMAPPED -> { commandStatus = value; lastOk = false; log("WAIT · $value") }
                    VoiceListeningService.ACTION_MOOD -> {
                        val parts = value.split("|", limit = 3)
                        log("TONE · ${parts.firstOrNull()?.lowercase().orEmpty()}")
                    }
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(VoiceListeningService.ACTION_HEARD)
            addAction(VoiceListeningService.ACTION_PARTIAL)
            addAction(VoiceListeningService.ACTION_STATE)
            addAction(VoiceListeningService.ACTION_ERROR)
            addAction(VoiceListeningService.ACTION_UNDERSTOOD)
            addAction(VoiceListeningService.ACTION_ACTION)
            addAction(VoiceListeningService.ACTION_UNMAPPED)
            addAction(VoiceListeningService.ACTION_MOOD)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            context.registerReceiver(receiver, filter)
        }
        onDispose { runCatching { context.unregisterReceiver(receiver) } }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Header with live connection & ping pills
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    nickname,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = SeaflowColors.TextPrimary
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    ConnectionPill(
                        label = when {
                            companionState.connected && companionState.pingMs != null ->
                                "TV App · ${companionState.pingMs}ms"
                            companionState.connected -> "TV App · LIVE"
                            companionState.connecting -> "TV App · Connecting"
                            else -> "TV App · OFF"
                        },
                        color = if (companionState.connected) SeaflowColors.Success
                        else if (companionState.connecting) SeaflowColors.Warning
                        else SeaflowColors.Error
                    )
                    ConnectionPill(
                        label = if (atvClient?.isConnected() == true) "ATV Remote · ON" else "ATV Remote · OFF",
                        color = if (atvClient?.isConnected() == true) SeaflowColors.Cyan else SeaflowColors.TextDim
                    )
                }
            }
            TactileButton(
                text = "Back",
                onClick = onDisconnect,
                filled = false,
                haptics = haptics
            )
        }

        // Signature synchronized Glass Assistant Panel + Mascot
        GlassAssistantPanel(
            snapshot = voiceSnapshot,
            syncConnected = companionState.connected,
            wakePhrase = "Hey $nickname"
        )

        // Live action confirmation banner
        AnimatedVisibility(
            visible = commandStatus.isNotBlank() || companionState.lastActionStatus.isNotBlank(),
            enter = fadeIn() + slideInVertically(),
            exit = fadeOut()
        ) {
            GlassCard(
                borderColor = if (lastOk && companionState.lastActionOk) {
                    SeaflowColors.Success.copy(alpha = 0.55f)
                } else {
                    SeaflowColors.Warning.copy(alpha = 0.65f)
                },
                cornerRadius = 16.dp,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)
            ) {
                Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        commandStatus,
                        color = if (lastOk) SeaflowColors.AquaSoft else SeaflowColors.Warning,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium
                    )
                    if (companionState.lastActionStatus.isNotBlank()) {
                        Text(
                            "TV Reply: ${companionState.lastActionStatus}",
                            color = if (companionState.lastActionOk) SeaflowColors.Success else SeaflowColors.Error,
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                }
            }
        }

        // Hero Push-to-Talk Orb + Wake Mode toggle + Ping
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
                Text(
                    "Tap orb to speak any command (English or Hinglish)",
                    color = SeaflowColors.TextMuted,
                    style = MaterialTheme.typography.bodySmall
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TactileButton(
                        text = if (wakeModeOn) "“Hey $nickname” ON" else "Enable Wake Mode",
                        filled = wakeModeOn,
                        accent = SeaflowColors.Aqua,
                        haptics = haptics,
                        modifier = Modifier.weight(1.4f),
                        onClick = {
                            if (wakeModeOn) {
                                context.startService(
                                    Intent(context, VoiceListeningService::class.java)
                                        .setAction(VoiceListeningService.ACTION_STOP_WAKE_MODE)
                                )
                                showFeedback(true, "Wake mode paused")
                            } else {
                                triggerVoiceAction(VoiceListeningService.ACTION_START_WAKE_MODE)
                            }
                        }
                    )
                    if (companionState.connected) {
                        TactileButton(
                            text = "Ping TV",
                            filled = false,
                            haptics = haptics,
                            modifier = Modifier.weight(0.8f),
                            onClick = {
                                companionClient.sendPingNow()
                                showFeedback(true, "Pinging TV…")
                            }
                        )
                    }
                }

                // Quick 1-tap command chips
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    listOf("open youtube", "volume up", "volume down", "pause", "go home", "go back").forEach { chip ->
                        TactileButton(
                            text = chip.replaceFirstChar { it.uppercase() },
                            filled = false,
                            fontSizeSp = 12f,
                            cornerRadius = 999.dp,
                            haptics = haptics,
                            onClick = {
                                ContextCompat.startForegroundService(
                                    context,
                                    voiceServiceIntent(VoiceListeningService.ACTION_TRIGGER_PROMPT)
                                        .putExtra(VoiceListeningService.EXTRA_TEXT, chip)
                                )
                            }
                        )
                    }
                }

                // Active Microphone Selector
                Text("ACTIVE MICROPHONE", color = SeaflowColors.TextDim, style = MaterialTheme.typography.labelSmall)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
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
                            accent = if (source == MicSource.MUTED) SeaflowColors.Warning else SeaflowColors.Aqua,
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
                                showFeedback(true, "Mic: $label")
                            }
                        )
                    }
                }

                // Typed command bar
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextField(
                        value = quickCommand,
                        onValueChange = { quickCommand = it },
                        modifier = Modifier.weight(1f),
                        label = { Text("Command (e.g. youtube kholo)") },
                        singleLine = true
                    )
                    TactileButton(
                        text = "Send",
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

        // Tactile Circular D-Pad & Media Controls
        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text("REMOTE CONTROL", color = SeaflowColors.Cyan, style = MaterialTheme.typography.labelLarge)
                CircularDpad(
                    haptics = haptics,
                    onUp = { runKey("Up", VoiceCommandParser.KEY_DPAD_UP) },
                    onDown = { runKey("Down", VoiceCommandParser.KEY_DPAD_DOWN) },
                    onLeft = { runKey("Left", VoiceCommandParser.KEY_DPAD_LEFT) },
                    onRight = { runKey("Right", VoiceCommandParser.KEY_DPAD_RIGHT) },
                    onOk = { runKey("Select", VoiceCommandParser.KEY_DPAD_CENTER) }
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TactileButton("↩ Back", { runKey("Back", VoiceCommandParser.KEY_BACK) }, Modifier.weight(1f), filled = false, haptics = haptics)
                    TactileButton("⌂ Home", { runKey("Home", VoiceCommandParser.KEY_HOME) }, Modifier.weight(1f), filled = false, haptics = haptics)
                    TactileButton("☰ Menu", { runKey("Menu", VoiceCommandParser.KEY_MENU) }, Modifier.weight(1f), filled = false, haptics = haptics)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TactileButton("Vol −", { runVolume(VolumeAction.DOWN, "Volume down", VoiceCommandParser.KEY_VOLUME_DOWN) }, Modifier.weight(1f), haptics = haptics)
                    TactileButton("Mute", { runVolume(VolumeAction.MUTE, "Mute", VoiceCommandParser.KEY_VOLUME_MUTE) }, Modifier.weight(1f), filled = false, accent = SeaflowColors.Warning, haptics = haptics)
                    TactileButton("Vol +", { runVolume(VolumeAction.UP, "Volume up", VoiceCommandParser.KEY_VOLUME_UP) }, Modifier.weight(1f), haptics = haptics)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TactileButton("⏮", { runMedia(MediaAction.PREVIOUS, "Previous") }, Modifier.weight(1f), filled = false, haptics = haptics)
                    TactileButton("⏪", { runMedia(MediaAction.REWIND, "Rewind") }, Modifier.weight(1f), filled = false, haptics = haptics)
                    TactileButton("⏯", { runMedia(MediaAction.PLAY_PAUSE, "Play / Pause") }, Modifier.weight(1.2f), accent = SeaflowColors.Aqua, haptics = haptics)
                    TactileButton("⏩", { runMedia(MediaAction.FAST_FORWARD, "Fast Forward") }, Modifier.weight(1f), filled = false, haptics = haptics)
                    TactileButton("⏭", { runMedia(MediaAction.NEXT, "Next") }, Modifier.weight(1f), filled = false, haptics = haptics)
                }
                TactileButton(
                    text = "⏻  TV Power",
                    onClick = { runKey("Power", VoiceCommandParser.KEY_TV_POWER) },
                    modifier = Modifier.fillMaxWidth(),
                    filled = false,
                    accent = SeaflowColors.Error,
                    haptics = haptics
                )
            }
        }

        // TV Apps Launcher
        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("TV APPLICATIONS", color = SeaflowColors.Cyan, style = MaterialTheme.typography.labelLarge)
                    if (companionState.connected) {
                        TactileButton(
                            text = "Refresh",
                            filled = false,
                            fontSizeSp = 12f,
                            haptics = haptics,
                            onClick = { companionClient.refreshAppList(); showFeedback(true, "Refreshing TV apps…") }
                        )
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    TactileButton("YouTube", { runLaunchApp("YouTube", "https://www.youtube.com") }, haptics = haptics)
                    TactileButton("Music", { runLaunchApp("YouTube Music", "https://music.youtube.com") }, accent = SeaflowColors.Aqua, haptics = haptics)
                    TactileButton("Netflix", { runLaunchApp("Netflix", "https://www.netflix.com") }, filled = false, haptics = haptics)
                    TactileButton("Prime", { runLaunchApp("Prime Video", "https://www.primevideo.com") }, filled = false, haptics = haptics)
                    TactileButton("Hotstar", { runLaunchApp("Hotstar", "https://www.hotstar.com") }, filled = false, haptics = haptics)
                    TactileButton("ChatGPT", { runLaunchApp("ChatGPT", "https://chatgpt.com/") }, filled = false, haptics = haptics)
                    TactileButton("Gemini", { runLaunchApp("Gemini", "https://gemini.google.com/") }, filled = false, haptics = haptics)
                }
                if (companionState.installedApps.isNotEmpty()) {
                    Text(
                        "Installed on TV (${companionState.installedApps.size})",
                        color = SeaflowColors.TextMuted,
                        style = MaterialTheme.typography.labelSmall
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        companionState.installedApps.take(20).forEach { app ->
                            TactileButton(
                                text = app.label.take(18),
                                filled = false,
                                fontSizeSp = 12f,
                                haptics = haptics,
                                onClick = {
                                    companionClient.launchApp(app.packageName)
                                    showFeedback(true, "Launching ${app.label}")
                                }
                            )
                        }
                    }
                }
            }
        }

        // Type text & Open URL
        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TextField(
                    value = tvText,
                    onValueChange = { tvText = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Type into focused TV field") },
                    singleLine = true
                )
                TactileButton(
                    text = "Send Text to TV",
                    enabled = tvText.isNotBlank(),
                    filled = false,
                    haptics = haptics,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        val txt = tvText
                        tvText = ""
                        if (atvClient != null && atvClient.isConnected()) {
                            atvClient.sendText(txt) { ok, err ->
                                mainHandler.post { showFeedback(ok, if (ok) "Text sent" else err ?: "Text failed") }
                            }
                        } else if (companionState.connected) {
                            companionClient.sendText(txt)
                            showFeedback(true, "Text sent to TV App")
                        } else {
                            showFeedback(false, "Connect to your TV first")
                        }
                    }
                )
                TextField(
                    value = website,
                    onValueChange = { website = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Website URL") },
                    singleLine = true
                )
                TactileButton(
                    text = "Open Website on TV",
                    enabled = website.isNotBlank(),
                    filled = false,
                    haptics = haptics,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { runUrl(website); website = "" }
                )
            }
        }

        // Live activity log
        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text("LIVE ACTIVITY", color = SeaflowColors.AquaSoft, style = MaterialTheme.typography.labelLarge)
                if (activityLog.isEmpty()) {
                    Text(
                        "Tap the glowing mic orb and speak — every transcript, command, and TV reply appears here.",
                        color = SeaflowColors.TextDim,
                        style = MaterialTheme.typography.bodySmall
                    )
                } else {
                    activityLog.forEach {
                        Text(it, color = SeaflowColors.TextMuted, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }

        Text("ATV Link: $atvStatus", color = SeaflowColors.TextDim, style = MaterialTheme.typography.labelSmall)
        StgFooter()
    }
}
