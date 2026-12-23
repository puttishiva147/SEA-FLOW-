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
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.seaflow.shared.protocol.CompanionPairingProtocol
import com.seaflow.shared.protocol.QrCodeGenerator
import com.seaflow.shared.ui.GlassAssistantPanel
import com.seaflow.shared.ui.SeaflowColors
import com.seaflow.shared.ui.SeaflowTheme
import com.seaflow.shared.ui.StgFooter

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
        else runCatching { QrCodeGenerator.encodeToBitmap(state.qrUri, sizePx = 420) }.getOrNull()
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = SeaflowColors.DeepNavy
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = 36.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Header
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
                        modifier = Modifier.size(48.dp)
                    )
                    Column {
                        Row {
                            Text("SEA ", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = SeaflowColors.TextPrimary)
                            Text("FLOW", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = SeaflowColors.Cyan)
                            Text("  TV", style = MaterialTheme.typography.headlineSmall, color = SeaflowColors.TextMuted)
                        }
                        Text(
                            text = if (state.connectedPhoneName != null) {
                                "Connected to ${state.connectedPhoneName}  ·  mTLS encrypted"
                            } else {
                                "${state.mdnsStatus}  ·  ${state.localIp}:${state.port}"
                            },
                            color = if (state.connectedPhoneName != null) SeaflowColors.Success else SeaflowColors.TextMuted,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
                Text(
                    text = state.lastStatus,
                    color = SeaflowColors.AquaSoft,
                    style = MaterialTheme.typography.labelLarge
                )
            }

            // Incoming pairing confirmation banner (requires explicit user confirmation on TV!)
            state.pendingPair?.let { pending ->
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    color = SeaflowColors.ElevatedPanel,
                    border = BorderStroke(2.dp, SeaflowColors.Cyan)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(20.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("PAIRING REQUEST", color = SeaflowColors.Cyan, style = MaterialTheme.typography.labelLarge)
                            Text(
                                "Confirm code for ${pending.phoneDeviceName}",
                                style = MaterialTheme.typography.titleLarge,
                                color = SeaflowColors.TextPrimary
                            )
                            Text(
                                CompanionPairingProtocol.formatCodeForDisplay(pending.verificationCode),
                                style = MaterialTheme.typography.displaySmall,
                                color = SeaflowColors.Aqua,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Button(
                                onClick = { TvCompanionServerService.instance?.decidePendingPairing(true) },
                                colors = ButtonDefaults.buttonColors(containerColor = SeaflowColors.Aqua)
                            ) {
                                Text("Confirm Pair")
                            }
                            OutlinedButton(
                                onClick = { TvCompanionServerService.instance?.decidePendingPairing(false) }
                            ) {
                                Text("Reject")
                            }
                        }
                    }
                }
            }

            // Main two-column TV layout
            Row(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(24.dp)
            ) {
                // Left column: Synchronized Glass Assistant Panel + TV Mic & Permissions
                Column(
                    modifier = Modifier.weight(1.2f).fillMaxHeight().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    GlassAssistantPanel(
                        snapshot = state.assistant,
                        syncConnected = state.connectedPhoneName != null,
                        wakePhrase = "Hey SeaFlow"
                    )

                    Card(
                        colors = CardDefaults.cardColors(containerColor = SeaflowColors.OceanSurface),
                        shape = RoundedCornerShape(20.dp)
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text("TV MICROPHONE & AUDIO", color = SeaflowColors.Cyan, style = MaterialTheme.typography.labelLarge)
                            Text(
                                text = when {
                                    state.tvMicCapturing && state.tvMicMuted -> "TV Mic: ACTIVE (MUTED)"
                                    state.tvMicCapturing -> "TV Mic: LIVE  ·  Streaming encrypted PCM16"
                                    else -> "TV Mic: OFF (Enable only when you want TV listening)"
                                },
                                color = if (state.tvMicCapturing && !state.tvMicMuted) SeaflowColors.Success else SeaflowColors.TextMuted,
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Text(
                                text = "Hardware FX: NS ${yn(state.tvEffects.noiseSuppressor)}  ·  AEC ${yn(state.tvEffects.echoCanceler)}  ·  AGC ${yn(state.tvEffects.automaticGainControl)}",
                                color = SeaflowColors.TextDim,
                                style = MaterialTheme.typography.bodySmall
                            )
                            Text(
                                text = "Voice identity: ${state.voiceProfileName}",
                                color = SeaflowColors.TextDim,
                                style = MaterialTheme.typography.bodySmall
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Button(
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
                                ) {
                                    Text(if (state.tvMicCapturing) "Stop TV Mic" else "Enable TV Mic")
                                }
                                if (state.tvMicCapturing) {
                                    OutlinedButton(
                                        onClick = {
                                            TvCompanionServerService.instance?.setTvMicMuted(!state.tvMicMuted)
                                        }
                                    ) {
                                        Text(if (state.tvMicMuted) "Unmute Mic" else "Mute Mic")
                                    }
                                }
                            }
                        }
                    }

                    // Optional system helpers row
                    Card(
                        colors = CardDefaults.cardColors(containerColor = SeaflowColors.OceanSurface),
                        shape = RoundedCornerShape(20.dp)
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text("OPTIONAL TV HELPERS", color = SeaflowColors.Cyan, style = MaterialTheme.typography.labelLarge)
                            Text(
                                "Accessibility: ${if (state.accessibilityEnabled) "ENABLED (Back/DPad/Text active)" else "Optional — enable for Back/DPad"}  ·  Overlay: ${if (state.overlayPermissionGranted) "ENABLED" else "Optional"}",
                                color = SeaflowColors.TextMuted,
                                style = MaterialTheme.typography.bodySmall
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                OutlinedButton(onClick = {
                                    runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                                }) { Text("Accessibility") }
                                OutlinedButton(onClick = {
                                    runCatching {
                                        context.startActivity(
                                            Intent(
                                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                                Uri.parse("package:${context.packageName}")
                                            )
                                        )
                                    }
                                }) { Text("Overlay Permission") }
                            }
                        }
                    }
                }

                // Right column: Live Pairing QR + Paired Phones + Revoke
                Column(
                    modifier = Modifier.weight(0.95f).fillMaxHeight().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = SeaflowColors.OceanSurface),
                        shape = RoundedCornerShape(20.dp)
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(18.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text("SCAN WITH SEA FLOW MOBILE", color = SeaflowColors.Cyan, style = MaterialTheme.typography.labelLarge)
                            if (qrBitmap != null) {
                                Box(
                                    modifier = Modifier
                                        .size(196.dp)
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(androidx.compose.ui.graphics.Color.White)
                                        .padding(10.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Image(
                                        bitmap = qrBitmap.asImageBitmap(),
                                        contentDescription = "SEA FLOW TV pairing QR code",
                                        modifier = Modifier.fillMaxSize()
                                    )
                                }
                            }
                            Text(
                                text = "One-time session expires in ${state.pairingRemainingSeconds}s  ·  No reusable secrets",
                                color = SeaflowColors.TextMuted,
                                style = MaterialTheme.typography.bodySmall
                            )
                            Text(
                                text = "Manual IP: ${state.localIp.ifBlank { "Check Wi-Fi" }}:${state.port}",
                                color = SeaflowColors.AquaSoft,
                                style = MaterialTheme.typography.labelMedium
                            )
                            OutlinedButton(onClick = {
                                TvCompanionServerService.instance?.refreshQrSession(forceRotate = true)
                            }) {
                                Text("Refresh QR Code")
                            }
                        }
                    }

                    Card(
                        colors = CardDefaults.cardColors(containerColor = SeaflowColors.OceanSurface),
                        shape = RoundedCornerShape(20.dp)
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text("PAIRED PHONES (${state.pairedPeers.size})", color = SeaflowColors.Cyan, style = MaterialTheme.typography.labelLarge)
                            if (state.pairedPeers.isEmpty()) {
                                Text(
                                    "No phones paired yet. Scan the QR code above from SEA FLOW Mobile.",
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
                                        TextButton(onClick = {
                                            TvCompanionServerService.instance?.revokePeer(peer.deviceId)
                                        }) {
                                            Text("Revoke", color = SeaflowColors.Error)
                                        }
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
