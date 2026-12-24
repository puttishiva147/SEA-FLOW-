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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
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

    val micPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            TvCompanionServerService.instance?.toggleTvMic()
        }
    }

    val qrBitmap: Bitmap? = remember(state.qrUri) {
        if (state.qrUri.isBlank()) null
        else runCatching { QrCodeGenerator.encodeToBitmap(state.qrUri, sizePx = 480) }.getOrNull()
    }

    val expiryProgress = (state.pairingRemainingSeconds.toFloat() / CompanionConstants.PAIRING_EXPIRY_SECONDS.toFloat())
        .coerceIn(0f, 1f)

    OceanBackground(activeGlow = state.assistant.state.isActiveOverlayState || state.connectedPhoneName != null) {
        Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = 36.dp, vertical = 22.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Top bar with animated connection pill
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Image(
                        painter = painterResource(com.seaflow.shared.R.drawable.ic_seaflow_logo),
                        contentDescription = "SEA FLOW logo",
                        modifier = Modifier.size(50.dp)
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row {
                            Text("SEA ", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = SeaflowColors.TextPrimary)
                            Text("FLOW", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = SeaflowColors.Cyan)
                            Text("  TV", style = MaterialTheme.typography.headlineSmall, color = SeaflowColors.TextMuted)
                        }
                        Text(
                            text = "${state.mdnsStatus}  ·  ${state.localIp.ifBlank { "Waiting for Wi-Fi" }}:${state.port}",
                            color = SeaflowColors.TextMuted,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
                ConnectionPill(
                    label = if (state.connectedPhoneName != null) {
                        "CONNECTED · ${state.connectedPhoneName}"
                    } else if (state.serverRunning) {
                        "READY TO PAIR"
                    } else {
                        "STARTING…"
                    },
                    color = if (state.connectedPhoneName != null) SeaflowColors.Success
                    else if (state.serverRunning) SeaflowColors.Cyan
                    else SeaflowColors.Warning
                )
            }

            // Animated incoming pairing confirmation modal
            AnimatedVisibility(
                visible = state.pendingPair != null,
                enter = fadeIn() + scaleIn(initialScale = 0.94f),
                exit = fadeOut() + scaleOut(targetScale = 0.94f)
            ) {
                state.pendingPair?.let { pending ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(22.dp),
                        color = SeaflowColors.ElevatedPanel,
                        border = BorderStroke(2.5.dp, SeaflowColors.Aqua)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(22.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("PAIRING REQUEST", color = SeaflowColors.Aqua, style = MaterialTheme.typography.labelLarge)
                                Text(
                                    "Confirm this code matches ${pending.phoneDeviceName}",
                                    style = MaterialTheme.typography.titleLarge,
                                    color = SeaflowColors.TextPrimary
                                )
                                Text(
                                    CompanionPairingProtocol.formatCodeForDisplay(pending.verificationCode),
                                    style = MaterialTheme.typography.displayMedium,
                                    color = SeaflowColors.Cyan,
                                    fontWeight = FontWeight.ExtraBold
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                                TactileButton(
                                    text = "Confirm Pair",
                                    accent = SeaflowColors.Aqua,
                                    fontSizeSp = 15f,
                                    onClick = { TvCompanionServerService.instance?.decidePendingPairing(true) }
                                )
                                TactileButton(
                                    text = "Reject",
                                    filled = false,
                                    accent = SeaflowColors.Error,
                                    fontSizeSp = 15f,
                                    onClick = { TvCompanionServerService.instance?.decidePendingPairing(false) }
                                )
                            }
                        }
                    }
                }
            }

            // Main two-column Leanback dashboard
            Row(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(24.dp)
            ) {
                // Left: Glass Assistant + Quick Diagnostics + Live Command Feed
                Column(
                    modifier = Modifier.weight(1.2f).fillMaxHeight().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    GlassAssistantPanel(
                        snapshot = state.assistant,
                        syncConnected = state.connectedPhoneName != null,
                        wakePhrase = "Hey SeaFlow"
                    )

                    GlassCard(modifier = Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("TV CONTROLS & SELF-TEST", color = SeaflowColors.Cyan, style = MaterialTheme.typography.labelLarge)
                            Text(
                                text = "Voice: ${state.voiceProfileName}",
                                color = SeaflowColors.TextMuted,
                                style = MaterialTheme.typography.bodySmall
                            )
                            Text(
                                text = "TV Mic: ${
                                    when {
                                        state.tvMicCapturing && state.tvMicMuted -> "ACTIVE (MUTED)"
                                        state.tvMicCapturing -> "LIVE · Streaming PCM16"
                                        else -> "OFF"
                                    }
                                }  ·  NS ${yn(state.tvEffects.noiseSuppressor)}  ·  AEC ${yn(state.tvEffects.echoCanceler)}  ·  AGC ${yn(state.tvEffects.automaticGainControl)}",
                                color = SeaflowColors.TextDim,
                                style = MaterialTheme.typography.bodySmall
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                TactileButton(
                                    text = "Test Voice",
                                    accent = SeaflowColors.Aqua,
                                    onClick = { TvCompanionServerService.instance?.testAssistantVoice() }
                                )
                                TactileButton(
                                    text = if (state.tvMicCapturing) "Stop TV Mic" else "Enable TV Mic",
                                    filled = false,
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
                                        accent = SeaflowColors.Warning,
                                        onClick = { TvCompanionServerService.instance?.setTvMicMuted(!state.tvMicMuted) }
                                    )
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                TactileButton(
                                    text = if (state.accessibilityEnabled) "Accessibility: ON" else "Enable Accessibility",
                                    filled = false,
                                    accent = if (state.accessibilityEnabled) SeaflowColors.Success else SeaflowColors.Cyan,
                                    onClick = { runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) } }
                                )
                                TactileButton(
                                    text = if (state.overlayPermissionGranted) "Overlay: ON" else "Enable Overlay",
                                    filled = false,
                                    accent = if (state.overlayPermissionGranted) SeaflowColors.Success else SeaflowColors.Cyan,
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

                    // Live Activity Feed so user immediately sees real commands arriving on TV!
                    GlassCard(modifier = Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("LIVE TV ACTIVITY FEED", color = SeaflowColors.AquaSoft, style = MaterialTheme.typography.labelLarge)
                            if (state.recentEvents.isEmpty()) {
                                Text(
                                    "Commands received from SEA FLOW Mobile will appear here instantly.",
                                    color = SeaflowColors.TextDim,
                                    style = MaterialTheme.typography.bodySmall
                                )
                            } else {
                                state.recentEvents.forEach { line ->
                                    Text(line, color = SeaflowColors.TextPrimary, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }

                // Right: Live QR Reticle + Countdown + Paired Phones
                Column(
                    modifier = Modifier.weight(0.9f).fillMaxHeight().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    GlassCard(
                        modifier = Modifier.fillMaxWidth(),
                        borderColor = SeaflowColors.Cyan.copy(alpha = 0.55f),
                        contentPadding = PaddingValues(20.dp)
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Text("SCAN WITH SEA FLOW MOBILE", color = SeaflowColors.Cyan, style = MaterialTheme.typography.labelLarge)
                            if (qrBitmap != null) {
                                Box(
                                    modifier = Modifier
                                        .size(210.dp)
                                        .clip(RoundedCornerShape(20.dp))
                                        .background(Color.White)
                                        .padding(12.dp),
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
                                    .fillMaxWidth(0.85f)
                                    .height(5.dp)
                                    .clip(RoundedCornerShape(99.dp)),
                                color = if (state.pairingRemainingSeconds < 30) SeaflowColors.Warning else SeaflowColors.Aqua,
                                trackColor = Color(0x33405568)
                            )
                            Text(
                                text = "One-time QR expires in ${state.pairingRemainingSeconds}s  ·  IP ${state.localIp.ifBlank { "Check Wi-Fi" }}:${state.port}",
                                color = SeaflowColors.TextMuted,
                                style = MaterialTheme.typography.bodySmall
                            )
                            TactileButton(
                                text = "Refresh QR Code",
                                filled = false,
                                onClick = { TvCompanionServerService.instance?.refreshQrSession(forceRotate = true) }
                            )
                        }
                    }

                    GlassCard(modifier = Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("PAIRED PHONES (${state.pairedPeers.size})", color = SeaflowColors.Cyan, style = MaterialTheme.typography.labelLarge)
                            if (state.pairedPeers.isEmpty()) {
                                Text(
                                    "No phones paired yet. Open SEA FLOW Mobile and scan the QR code above.",
                                    color = SeaflowColors.TextMuted,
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
                                            Text(peer.deviceName, style = MaterialTheme.typography.titleSmall, color = SeaflowColors.TextPrimary)
                                            Text(
                                                "FP ${peer.fingerprintSha256.take(12).uppercase()}…",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = SeaflowColors.TextDim
                                            )
                                        }
                                        TactileButton(
                                            text = "Revoke",
                                            filled = false,
                                            accent = SeaflowColors.Error,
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
