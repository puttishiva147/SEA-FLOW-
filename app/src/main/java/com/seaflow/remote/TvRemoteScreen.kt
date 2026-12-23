package com.seaflow.remote

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.seaflow.remote.protocol.CompanionClient
import com.seaflow.remote.protocol.TvRemoteClient
import com.seaflow.shared.protocol.MediaAction
import com.seaflow.shared.protocol.MicSource
import com.seaflow.shared.protocol.VolumeAction
import com.seaflow.shared.ui.GlassAssistantPanel
import com.seaflow.shared.ui.SeaflowColors
import com.seaflow.shared.ui.StgFooter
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
    val companionState by companionClient.state.collectAsState()
    val voiceRunning by VoiceListeningService.running.collectAsState()
    val voiceSnapshot by VoiceListeningService.snapshot.collectAsState()

    var commandStatus by remember { mutableStateOf("Ready") }
    var website by remember { mutableStateOf("") }
    var tvText by remember { mutableStateOf("") }
    var quickCommand by remember { mutableStateOf("") }
    val activityLog = remember { mutableStateListOf<String>() }

    fun log(line: String) {
        activityLog.add(0, line)
        while (activityLog.size > 16) activityLog.removeAt(activityLog.lastIndex)
    }

    fun voiceServiceIntent() = Intent(context, VoiceListeningService::class.java).apply {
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

    fun runKey(label: String, keyCode: Int) {
        val sentAtv = if (atvClient != null) {
            runCatching { atvClient.press(keyCode) }.isSuccess
        } else false
        val sentCompanion = if (!sentAtv && companionState.connected) {
            companionClient.pressKey(keyCode); true
        } else false
        val msg = when {
            sentAtv -> label
            sentCompanion -> "$label (via Companion)"
            else -> "Not connected for $label"
        }
        commandStatus = msg
        log("ACTION  ·  $msg")
    }

    fun runVolume(action: VolumeAction, label: String, atvKey: Int) {
        if (companionState.connected) {
            companionClient.volumeAction(action)
            commandStatus = label
            log("ACTION  ·  $label (Companion)")
        } else if (atvClient != null) {
            runCatching { atvClient.press(atvKey) }
                .onSuccess { commandStatus = label; log("ACTION  ·  $label") }
                .onFailure { commandStatus = it.localizedMessage ?: "Failed"; log("ERROR  ·  $commandStatus") }
        } else {
            commandStatus = "Connect to your TV first."
        }
    }

    fun runMedia(action: MediaAction, label: String) {
        if (companionState.connected) {
            companionClient.mediaAction(action)
            commandStatus = label
            log("MEDIA  ·  $label")
        } else if (atvClient != null) {
            runCatching { atvClient.press(VoiceCommandParser.KEY_MEDIA_PLAY_PAUSE) }
                .onSuccess { commandStatus = "Play / Pause"; log("MEDIA  ·  Play / Pause") }
                .onFailure { commandStatus = it.localizedMessage ?: "Failed"; log("ERROR  ·  $commandStatus") }
        } else {
            commandStatus = "Connect to your TV first."
        }
    }

    fun runLaunchApp(name: String, fallbackUrl: String) {
        if (companionState.connected) {
            companionClient.launchApp(name, fallbackUrl)
            commandStatus = "Launching $name on TV"
            log("APP  ·  $name")
        } else if (atvClient != null) {
            runCatching { atvClient.launchAppLink(fallbackUrl) }
                .onSuccess { commandStatus = "Opening $name"; log("LINK  ·  $name") }
                .onFailure { commandStatus = it.localizedMessage ?: "Failed"; log("ERROR  ·  $commandStatus") }
        } else {
            commandStatus = "Connect to your TV first."
        }
    }

    fun runUrl(rawUrl: String) {
        val url = rawUrl.trim().let { if (it.startsWith("http://") || it.startsWith("https://")) it else "https://$it" }
        if (companionState.connected) {
            companionClient.launchUrl(url)
            commandStatus = "Opening $url"
            log("URL  ·  $url")
        } else if (atvClient != null) {
            runCatching { atvClient.launchAppLink(url) }
                .onSuccess { commandStatus = "Opening $url"; log("URL  ·  $url") }
                .onFailure { commandStatus = it.localizedMessage ?: "Failed"; log("ERROR  ·  $commandStatus") }
        } else {
            commandStatus = "Connect to your TV first."
        }
    }

    val micPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            ContextCompat.startForegroundService(context, voiceServiceIntent())
            commandStatus = "Listening started for “Hey $nickname”"
            log("SYSTEM  ·  Foreground listening started")
        } else {
            commandStatus = "Microphone permission is required for voice control."
            log("PERMISSION  ·  Microphone denied")
        }
    }

    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                val value = intent?.getStringExtra(VoiceListeningService.EXTRA_TEXT).orEmpty()
                when (intent?.action) {
                    VoiceListeningService.ACTION_HEARD -> log("HEARD  ·  $value")
                    VoiceListeningService.ACTION_STATE -> commandStatus = value
                    VoiceListeningService.ACTION_ERROR -> {
                        commandStatus = value
                        log("ERROR  ·  $value")
                    }
                    VoiceListeningService.ACTION_UNDERSTOOD -> log("INTENT  ·  $value")
                    VoiceListeningService.ACTION_ACTION -> {
                        commandStatus = value
                        log("ACTION  ·  $value")
                    }
                    VoiceListeningService.ACTION_UNMAPPED -> log("IGNORED  ·  $value")
                    VoiceListeningService.ACTION_MOOD -> {
                        val parts = value.split("|", limit = 3)
                        log("TONE  ·  ${parts.firstOrNull()?.lowercase().orEmpty()}")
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
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Header bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(nickname, style = MaterialTheme.typography.headlineSmall, color = SeaflowColors.TextPrimary)
                Text(
                    text = buildString {
                        append(if (companionState.connected) "Companion mTLS: ON" else "Companion: OFF")
                        append("  ·  ")
                        append(if (atvClient != null) "ATV Remote: ON" else "ATV Remote: OFF")
                    },
                    color = if (companionState.connected || atvClient != null) SeaflowColors.Success else SeaflowColors.Warning,
                    style = MaterialTheme.typography.bodySmall
                )
            }
            OutlinedButton(onClick = onDisconnect) { Text("Back") }
        }

        // Signature synchronized Glass Assistant Panel + Mascot
        GlassAssistantPanel(
            snapshot = voiceSnapshot,
            syncConnected = companionState.connected,
            wakePhrase = "Hey $nickname"
        )

        // Voice Controls & Microphone Selector
        Card(
            colors = CardDefaults.cardColors(containerColor = SeaflowColors.OceanSurface),
            shape = RoundedCornerShape(20.dp)
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("VOICE ASSISTANT  ·  “HEY ${nickname.uppercase()}”", color = SeaflowColors.Cyan, style = MaterialTheme.typography.labelLarge)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                                ContextCompat.startForegroundService(context, voiceServiceIntent())
                                commandStatus = "Listening started"
                                log("SYSTEM  ·  Listening enabled")
                            } else {
                                micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        },
                        enabled = !voiceRunning,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(if (voiceRunning) "Listening ON" else "Start Listening")
                    }
                    OutlinedButton(
                        onClick = {
                            context.stopService(Intent(context, VoiceListeningService::class.java))
                            commandStatus = "Listening stopped"
                            log("SYSTEM  ·  Listening stopped")
                        },
                        enabled = voiceRunning,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Stop")
                    }
                }

                // Microphone selector
                Text("ACTIVE MICROPHONE", color = SeaflowColors.TextMuted, style = MaterialTheme.typography.labelSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(
                        MicSource.PHONE to "Phone",
                        MicSource.TV to "TV",
                        MicSource.AUTO to "Auto",
                        MicSource.MUTED to "Mute"
                    ).forEach { (source, label) ->
                        val selected = voiceSnapshot.activeMic == source
                        if (selected) {
                            Button(
                                onClick = {
                                    context.startService(
                                        Intent(context, VoiceListeningService::class.java)
                                            .setAction(VoiceListeningService.ACTION_SELECT_MIC)
                                            .putExtra(VoiceListeningService.EXTRA_MIC_SOURCE, source.name)
                                    )
                                    companionClient.selectMic(source, source == MicSource.MUTED)
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = SeaflowColors.Aqua)
                            ) { Text(label) }
                        } else {
                            OutlinedButton(
                                onClick = {
                                    context.startService(
                                        Intent(context, VoiceListeningService::class.java)
                                            .setAction(VoiceListeningService.ACTION_SELECT_MIC)
                                            .putExtra(VoiceListeningService.EXTRA_MIC_SOURCE, source.name)
                                    )
                                    companionClient.selectMic(source, source == MicSource.MUTED)
                                }
                            ) { Text(label) }
                        }
                    }
                }

                if (companionState.connected) {
                    Text(
                        text = "TV Mic: ${if (companionState.tvMicAvailable) "Available" else "Off"} · NS ${yn(companionState.tvEffects.noiseSuppressor)} · AEC ${yn(companionState.tvEffects.echoCanceler)} · AGC ${yn(companionState.tvEffects.automaticGainControl)}",
                        color = SeaflowColors.TextDim,
                        style = MaterialTheme.typography.labelSmall
                    )
                }

                // Quick typed assistant command (great for testing & quiet rooms!)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextField(
                        value = quickCommand,
                        onValueChange = { quickCommand = it },
                        modifier = Modifier.weight(1f),
                        label = { Text("Ask SEA FLOW (e.g. open youtube)") },
                        singleLine = true
                    )
                    Button(
                        onClick = {
                            if (quickCommand.isNotBlank()) {
                                val cmd = quickCommand.trim()
                                quickCommand = ""
                                ContextCompat.startForegroundService(
                                    context,
                                    voiceServiceIntent()
                                        .setAction(VoiceListeningService.ACTION_TRIGGER_PROMPT)
                                        .putExtra(VoiceListeningService.EXTRA_TEXT, cmd)
                                )
                            }
                        },
                        enabled = quickCommand.isNotBlank()
                    ) { Text("Run") }
                }

                Text(
                    "Uses Android SpeechRecognizer inside a user-started foreground service (not offline DSP always-on wake-word).",
                    color = SeaflowColors.TextDim,
                    style = MaterialTheme.typography.labelSmall
                )
            }
        }

        // D-Pad & Navigation
        Card(
            colors = CardDefaults.cardColors(containerColor = SeaflowColors.OceanSurface),
            shape = RoundedCornerShape(20.dp)
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text("REMOTE CONTROL", color = SeaflowColors.Cyan, style = MaterialTheme.typography.labelLarge)
                Button(onClick = { runKey("Up", VoiceCommandParser.KEY_DPAD_UP) }) { Text("▲") }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    Button(onClick = { runKey("Left", VoiceCommandParser.KEY_DPAD_LEFT) }) { Text("◀") }
                    Button(onClick = { runKey("Select", VoiceCommandParser.KEY_DPAD_CENTER) }) { Text("OK") }
                    Button(onClick = { runKey("Right", VoiceCommandParser.KEY_DPAD_RIGHT) }) { Text("▶") }
                }
                Button(onClick = { runKey("Down", VoiceCommandParser.KEY_DPAD_DOWN) }) { Text("▼") }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    OutlinedButton(onClick = { runKey("Back", VoiceCommandParser.KEY_BACK) }) { Text("Back") }
                    OutlinedButton(onClick = { runKey("Home", VoiceCommandParser.KEY_HOME) }) { Text("Home") }
                    OutlinedButton(onClick = { runKey("Menu", VoiceCommandParser.KEY_MENU) }) { Text("Menu") }
                    OutlinedButton(onClick = { runKey("Power", VoiceCommandParser.KEY_TV_POWER) }) { Text("Power") }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    Button(onClick = { runVolume(VolumeAction.UP, "Volume up", VoiceCommandParser.KEY_VOLUME_UP) }) { Text("Vol +") }
                    Button(onClick = { runVolume(VolumeAction.DOWN, "Volume down", VoiceCommandParser.KEY_VOLUME_DOWN) }) { Text("Vol −") }
                    OutlinedButton(onClick = { runVolume(VolumeAction.MUTE, "Mute", VoiceCommandParser.KEY_VOLUME_MUTE) }) { Text("Mute") }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    OutlinedButton(onClick = { runMedia(MediaAction.PREVIOUS, "Previous") }) { Text("⏮") }
                    OutlinedButton(onClick = { runMedia(MediaAction.REWIND, "Rewind") }) { Text("⏪") }
                    Button(onClick = { runMedia(MediaAction.PLAY_PAUSE, "Play / Pause") }) { Text("⏯") }
                    OutlinedButton(onClick = { runMedia(MediaAction.STOP, "Stop") }) { Text("⏹") }
                    OutlinedButton(onClick = { runMedia(MediaAction.FAST_FORWARD, "Fast Forward") }) { Text("⏩") }
                    OutlinedButton(onClick = { runMedia(MediaAction.NEXT, "Next") }) { Text("⏭") }
                }
            }
        }

        // Quick Apps & Real Installed TV Apps from Companion
        Card(
            colors = CardDefaults.cardColors(containerColor = SeaflowColors.OceanSurface),
            shape = RoundedCornerShape(20.dp)
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("TV APPLICATIONS", color = SeaflowColors.Cyan, style = MaterialTheme.typography.labelLarge)
                    if (companionState.connected) {
                        OutlinedButton(onClick = { companionClient.refreshAppList() }) { Text("Refresh") }
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { runLaunchApp("YouTube", "https://www.youtube.com") }) { Text("YouTube") }
                    Button(onClick = { runLaunchApp("YouTube Music", "https://music.youtube.com") }) { Text("Music") }
                    OutlinedButton(onClick = { runLaunchApp("Netflix", "https://www.netflix.com") }) { Text("Netflix") }
                    OutlinedButton(onClick = { runLaunchApp("Prime Video", "https://www.primevideo.com") }) { Text("Prime") }
                    OutlinedButton(onClick = { runLaunchApp("Hotstar", "https://www.hotstar.com") }) { Text("Hotstar") }
                    OutlinedButton(onClick = { runLaunchApp("ChatGPT", "https://chatgpt.com/") }) { Text("ChatGPT") }
                    OutlinedButton(onClick = { runLaunchApp("Gemini", "https://gemini.google.com/") }) { Text("Gemini") }
                }
                if (companionState.installedApps.isNotEmpty()) {
                    Text(
                        "Installed on TV (${companionState.installedApps.size})",
                        color = SeaflowColors.TextMuted,
                        style = MaterialTheme.typography.labelSmall
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        companionState.installedApps.take(18).forEach { app ->
                            OutlinedButton(onClick = {
                                companionClient.launchApp(app.packageName)
                                commandStatus = "Launching ${app.label}"
                                log("APP  ·  ${app.label}")
                            }) {
                                Text(app.label.take(18))
                            }
                        }
                    }
                }
            }
        }

        // Text input & Website URL
        Card(
            colors = CardDefaults.cardColors(containerColor = SeaflowColors.OceanSurface),
            shape = RoundedCornerShape(20.dp)
        ) {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TextField(
                    value = tvText,
                    onValueChange = { tvText = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Type into focused TV field") },
                    singleLine = true
                )
                OutlinedButton(
                    onClick = {
                        val txt = tvText
                        if (atvClient != null) {
                            runCatching { atvClient.sendText(txt) }
                                .onSuccess { commandStatus = "Text sent"; log("TEXT  ·  Sent to TV"); tvText = "" }
                                .onFailure { commandStatus = it.localizedMessage ?: "Failed" }
                        } else if (companionState.connected) {
                            companionClient.sendText(txt); commandStatus = "Text sent via Companion"; tvText = ""
                        }
                    },
                    enabled = tvText.isNotBlank(),
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Send Text to TV") }

                TextField(
                    value = website,
                    onValueChange = { website = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Website URL") },
                    singleLine = true
                )
                OutlinedButton(
                    onClick = { runUrl(website); website = "" },
                    enabled = website.isNotBlank(),
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Open Website on TV") }
            }
        }

        // Live activity log
        Card(
            colors = CardDefaults.cardColors(containerColor = SeaflowColors.OceanSurface),
            shape = RoundedCornerShape(20.dp)
        ) {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("LIVE ACTIVITY  ·  $commandStatus", color = SeaflowColors.AquaSoft, style = MaterialTheme.typography.labelLarge)
                if (companionState.lastActionStatus.isNotBlank()) {
                    Text("TV: ${companionState.lastActionStatus}", color = SeaflowColors.TextMuted, style = MaterialTheme.typography.bodySmall)
                }
                if (activityLog.isEmpty()) {
                    Text(
                        "Voice transcripts, commands, and TV responses will appear here.",
                        color = SeaflowColors.TextDim,
                        style = MaterialTheme.typography.bodySmall
                    )
                } else {
                    activityLog.forEach { Text(it, color = SeaflowColors.TextMuted, style = MaterialTheme.typography.bodySmall) }
                }
            }
        }

        Text(
            "Status: $atvStatus",
            color = SeaflowColors.TextDim,
            style = MaterialTheme.typography.labelSmall
        )
        StgFooter()
    }
}

private fun yn(flag: Boolean): String = if (flag) "ON" else "OFF"
