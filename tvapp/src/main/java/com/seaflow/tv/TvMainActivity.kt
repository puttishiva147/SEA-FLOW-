package com.seaflow.tv

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.seaflow.shared.protocol.CompanionConstants
import com.seaflow.shared.protocol.CompanionPairingProtocol
import com.seaflow.shared.protocol.QrCodeGenerator
import com.seaflow.shared.ui.ConnectionPill
import com.seaflow.shared.ui.GlassAssistantPanel
import com.seaflow.shared.ui.GlassCard
import com.seaflow.shared.ui.OceanBackground
import com.seaflow.shared.ui.SeaflowColors
import com.seaflow.shared.ui.SeaflowTheme
import com.seaflow.shared.ui.SeaflowWordmark
import com.seaflow.shared.ui.StgFooter
import com.seaflow.shared.ui.TactileButton

class TvMainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ContextCompat.startForegroundService(this, Intent(this, TvCompanionServerService::class.java))
        } else {
            startService(Intent(this, TvCompanionServerService::class.java))
        }
        setContent {
            SeaflowTheme {
                TvCompanionScreen()
            }
        }
    }
}

@Composable
private fun TvCompanionScreen() {
    val context = LocalContext.current
    val state by TvCompanionServerService.uiState.collectAsState()
    var showQrWhileConnected by remember { mutableStateOf(false) }

    LaunchedEffect(state.connectedPhoneName) {
        if (state.connectedPhoneName != null) {
            showQrWhileConnected = false
        }
    }

    val micPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) TvCompanionServerService.instance?.toggleTvMic()
    }

    val qrBitmap: Bitmap? = remember(state.qrUri) {
        if (state.qrUri.isBlank()) null
        else runCatching { QrCodeGenerator.encodeToBitmap(state.qrUri, sizePx = 560) }.getOrNull()
    }

    val expiryProgress = (state.pairingRemainingSeconds.toFloat() / CompanionConstants.PAIRING_EXPIRY_SECONDS.toFloat())
        .coerceIn(0f, 1f)

    OceanBackground(activeGlow = state.assistant.state.isActiveOverlayState || state.connectedPhoneName != null) {
        Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = 40.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Crisp clean-white architectural TV header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    SeaflowWordmark(darkSurface = false, markSize = 40.dp, fontSizeSp = 24f, suffix = "TV")
                    Text(
                        text = "${state.mdnsStatus}  ·  ${state.localIp.ifBlank { "Waiting for Wi-Fi" }}:${state.port}",
                        color = SeaflowColors.Muted,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                ConnectionPill(
                    label = when {
                        state.connectedPhoneName != null -> "CONNECTED · ${state.connectedPhoneName}"
                        state.serverRunning -> "READY TO PAIR"
                        else -> "STARTING…"
                    },
                    color = when {
                        state.connectedPhoneName != null -> SeaflowColors.Emerald
                        state.serverRunning -> SeaflowColors.Teal
                        else -> SeaflowColors.Amber
                    }
                )
            }

            // High-contrast incoming pairing confirmation modal
            AnimatedVisibility(
                visible = state.pendingPair != null,
                enter = fadeIn() + scaleIn(initialScale = 0.95f),
                exit = fadeOut() + scaleOut(targetScale = 0.95f)
            ) {
                state.pendingPair?.let { pending ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(22.dp),
                        color = SeaflowColors.Surface,
                        shadowElevation = 8.dp,
                        border = BorderStroke(2.5.dp, SeaflowColors.Teal)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(24.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                ConnectionPill(label = "PAIRING REQUEST", color = SeaflowColors.Teal)
                                Text(
                                    "Confirm code matches ${pending.phoneDeviceName}",
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = SeaflowColors.Charcoal
                                )
                                Text(
                                    CompanionPairingProtocol.formatCodeForDisplay(pending.verificationCode),
                                    style = MaterialTheme.typography.displayMedium,
                                    color = SeaflowColors.Charcoal,
                                    fontWeight = FontWeight.ExtraBold
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                                TactileButton(
                                    text = "Confirm Pair",
                                    accent = SeaflowColors.Emerald,
                                    fontSizeSp = 15f,
                                    onClick = { TvCompanionServerService.instance?.decidePendingPairing(true) }
                                )
                                TactileButton(
                                    text = "Reject",
                                    filled = false,
                                    accent = SeaflowColors.Coral,
                                    fontSizeSp = 15f,
                                    onClick = { TvCompanionServerService.instance?.decidePendingPairing(false) }
                                )
                            }
                        }
                    }
                }
            }

            // Main two-column clean white Leanback dashboard
            Row(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(24.dp)
            ) {
                // Left column: Assistant + TV Controls + Live Activity Feed
                Column(
                    modifier = Modifier.weight(1.18f).fillMaxHeight().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    GlassAssistantPanel(
                        snapshot = state.assistant,
                        syncConnected = state.connectedPhoneName != null,
                        wakePhrase = "Hey SeaFlow"
                    )

                    GlassCard(modifier = Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("TV CONTROLS & PERMISSIONS", color = SeaflowColors.Teal, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                            Text(
                                text = "Voice: ${state.voiceProfileName}",
                                color = SeaflowColors.Slate,
                                style = MaterialTheme.typography.bodySmall
                            )
                            Text(
                                text = "Mic: ${
                                    when {
                                        state.tvMicCapturing && state.tvMicMuted -> "ACTIVE (MUTED)"
                                        state.tvMicCapturing -> "LIVE · Streaming PCM16"
                                        else -> "OFF"
                                    }
                                }  ·  NS ${yn(state.tvEffects.noiseSuppressor)}  ·  AEC ${yn(state.tvEffects.echoCanceler)}  ·  AGC ${yn(state.tvEffects.automaticGainControl)}",
                                color = SeaflowColors.Muted,
                                style = MaterialTheme.typography.bodySmall
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                TactileButton(
                                    text = "Test Voice",
                                    accent = SeaflowColors.Charcoal,
                                    onClick = { TvCompanionServerService.instance?.testAssistantVoice() }
                                )
                                TactileButton(
                                    text = if (state.tvMicCapturing) "Stop TV Mic" else "Enable TV Mic",
                                    filled = false,
                                    accent = SeaflowColors.Teal,
                                    onClick = {
                                        val granted = ContextCompat.checkSelfPermission(
                                            context,
                                            Manifest.permission.RECORD_AUDIO
                                        ) == PackageManager.PERMISSION_GRANTED
                                        if (granted || state.tvMicCapturing) {
                                            TvCompanionServerService.instance?.toggleTvMic()
                                        } else {
                                            micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                        }
                                    }
                                )
                                if (state.tvMicCapturing) {
                                    TactileButton(
                                        text = if (state.tvMicMuted) "Unmute Mic" else "Mute Mic",
                                        filled = false,
                                        accent = SeaflowColors.Coral,
                                        onClick = { TvCompanionServerService.instance?.setTvMicMuted(!state.tvMicMuted) }
                                    )
                                }
                            }
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (state.accessibilityEnabled) {
                                    ConnectionPill(label = "✓ Accessibility Active", color = SeaflowColors.Emerald)
                                } else {
                                    TactileButton(
                                        text = "Enable Accessibility",
                                        filled = false,
                                        accent = SeaflowColors.Amber,
                                        onClick = { runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) } }
                                    )
                                }
                                if (state.overlayPermissionGranted) {
                                    ConnectionPill(label = "✓ Overlay Active", color = SeaflowColors.Emerald)
                                } else {
                                    TactileButton(
                                        text = "Enable Overlay",
                                        filled = false,
                                        accent = SeaflowColors.Amber,
                                        onClick = {
                                            runCatching {
                                                context.startActivity(
                                                    Intent(
                                                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                                        Uri.parse("package:${context.packageName}")
                                                    )
                                                )
                                            }
                                        }
                                    )
                                }
                            }
                        }
                    }

                    GlassCard(modifier = Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("LIVE ACTIVITY FEED", color = SeaflowColors.Teal, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                            if (state.recentEvents.isEmpty()) {
                                Text(
                                    "Commands received from SEA FLOW Mobile appear here in real time.",
                                    color = SeaflowColors.Muted,
                                    style = MaterialTheme.typography.bodySmall
                                )
                            } else {
                                state.recentEvents.forEach { line ->
                                    Text(line, color = SeaflowColors.Charcoal, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }

                // Right column: Connected Phone card when active, or ultra-scannable QR card when unpaired/requested
                Column(
                    modifier = Modifier.weight(0.92f).fillMaxHeight().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    val activePhoneName = state.connectedPhoneName
                    if (activePhoneName != null && !showQrWhileConnected) {
                        GlassCard(
                            modifier = Modifier.fillMaxWidth(),
                            borderColor = SeaflowColors.Emerald.copy(alpha = 0.55f),
                            elevation = 4.dp,
                            contentPadding = PaddingValues(24.dp)
                        ) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                ConnectionPill(label = "ACTIVE LINK", color = SeaflowColors.Emerald)
                                Text(
                                    text = activePhoneName,
                                    style = MaterialTheme.typography.headlineSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = SeaflowColors.Charcoal
                                )
                                Text(
                                    text = "Encrypted mutual-TLS connection active. Ready for remote, keyboard, app launch & voice commands.",
                                    color = SeaflowColors.Slate,
                                    style = MaterialTheme.typography.bodySmall
                                )
                                Text(
                                    text = "TV IP: ${state.localIp.ifBlank { "Check Wi-Fi" }}  ·  Port: ${state.port}",
                                    color = SeaflowColors.Muted,
                                    style = MaterialTheme.typography.bodySmall
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    TactileButton(
                                        text = "Disconnect",
                                        filled = false,
                                        accent = SeaflowColors.Amber,
                                        onClick = { TvCompanionServerService.instance?.disconnectPhone() }
                                    )
                                    state.connectedPhoneId?.let { phoneId ->
                                        TactileButton(
                                            text = "Revoke",
                                            filled = false,
                                            accent = SeaflowColors.Coral,
                                            onClick = { TvCompanionServerService.instance?.revokePeer(phoneId) }
                                        )
                                    }
                                }
                                TactileButton(
                                    text = "Pair Another Phone (Show QR)",
                                    filled = false,
                                    accent = SeaflowColors.Teal,
                                    modifier = Modifier.fillMaxWidth(),
                                    onClick = {
                                        TvCompanionServerService.instance?.refreshQrSession(forceRotate = true)
                                        showQrWhileConnected = true
                                    }
                                )
                            }
                        }
                    } else {
                        GlassCard(
                            modifier = Modifier.fillMaxWidth(),
                            borderColor = SeaflowColors.BorderStrong,
                            elevation = 4.dp,
                            contentPadding = PaddingValues(22.dp)
                        ) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Text("SCAN WITH SEA FLOW MOBILE", color = SeaflowColors.Charcoal, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                                if (qrBitmap != null) {
                                    Box(
                                        modifier = Modifier
                                            .size(236.dp)
                                            .clip(RoundedCornerShape(16.dp))
                                            .background(Color.White)
                                            .padding(6.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Image(
                                            bitmap = qrBitmap.asImageBitmap(),
                                            contentDescription = "SEA FLOW TV pairing QR code",
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    }
                                }
                                LinearProgressIndicator(
                                    progress = { expiryProgress },
                                    modifier = Modifier
                                        .fillMaxWidth(0.88f)
                                        .height(5.dp)
                                        .clip(RoundedCornerShape(99.dp)),
                                    color = if (state.pairingRemainingSeconds < 30) SeaflowColors.Coral else SeaflowColors.Teal,
                                    trackColor = SeaflowColors.SurfaceSubtle
                                )
                                Text(
                                    text = "IP: ${state.localIp.ifBlank { "Check Wi-Fi" }}  ·  Port: ${state.port}  ·  ${state.pairingRemainingSeconds}s",
                                    color = SeaflowColors.Slate,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.Medium
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    TactileButton(
                                        text = "Refresh QR Code",
                                        filled = false,
                                        accent = SeaflowColors.Charcoal,
                                        onClick = { TvCompanionServerService.instance?.refreshQrSession(forceRotate = true) }
                                    )
                                    if (activePhoneName != null) {
                                        TactileButton(
                                            text = "Hide QR",
                                            filled = false,
                                            accent = SeaflowColors.Slate,
                                            onClick = { showQrWhileConnected = false }
                                        )
                                    }
                                }
                            }
                        }
                    }

                    GlassCard(modifier = Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("PAIRED PHONES (${state.pairedPeers.size})", color = SeaflowColors.Charcoal, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                            if (state.pairedPeers.isEmpty()) {
                                Text(
                                    "No phones paired yet. Scan the QR code above or enter this TV's IP address on your phone.",
                                    color = SeaflowColors.Muted,
                                    style = MaterialTheme.typography.bodySmall
                                )
                            } else {
                                state.pairedPeers.forEach { peer ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(peer.deviceName, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = SeaflowColors.Charcoal)
                                            Text(
                                                "FP ${peer.fingerprintSha256.take(12).uppercase()}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = SeaflowColors.Muted
                                            )
                                        }
                                        TactileButton(
                                            text = "Revoke",
                                            filled = false,
                                            accent = SeaflowColors.Coral,
                                            fontSizeSp = 12f,
                                            onClick = { TvCompanionServerService.instance?.revokePeer(peer.deviceId) }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            StgFooter()
        }
    }
}

private fun yn(flag: Boolean): String = if (flag) "ON" else "OFF"
