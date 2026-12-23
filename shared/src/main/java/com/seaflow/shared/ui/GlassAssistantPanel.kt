package com.seaflow.shared.ui

import androidx.annotation.RawRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.seaflow.shared.protocol.AssistantState
import com.seaflow.shared.protocol.AssistantSyncSnapshot
import com.seaflow.shared.protocol.MicSource
import com.seaflow.shared.protocol.SeaflowMood
import kotlin.math.abs
import kotlin.math.sin

/**
 * Shared translucent glass assistant panel rendered on both SEA FLOW Mobile and TV
 * so both endpoints look and behave like one unified assistant.
 */
@Composable
fun GlassAssistantPanel(
    snapshot: AssistantSyncSnapshot,
    syncConnected: Boolean,
    wakePhrase: String = "Hey SeaFlow",
    compactOverlay: Boolean = false,
    @RawRes gifRawResId: Int? = null,
    modifier: Modifier = Modifier
) {
    val accent by animateColorAsState(
        targetValue = when (snapshot.state) {
            AssistantState.WAKE -> SeaflowColors.Aqua
            AssistantState.LISTENING -> SeaflowColors.Aqua
            AssistantState.PROCESSING -> SeaflowColors.WaveBlue
            AssistantState.SPEAKING -> SeaflowColors.Cyan
            AssistantState.ERROR -> SeaflowColors.Error
            AssistantState.STANDBY -> SeaflowColors.AquaSoft
        },
        label = "assistant_accent"
    )

    val stateLabel = when (snapshot.state) {
        AssistantState.STANDBY -> "STANDBY"
        AssistantState.WAKE -> "AWAKE"
        AssistantState.LISTENING -> "LISTENING"
        AssistantState.PROCESSING -> "PROCESSING"
        AssistantState.SPEAKING -> "SPEAKING"
        AssistantState.ERROR -> "ATTENTION"
    }

    val micLabel = when {
        snapshot.micMuted || snapshot.activeMic == MicSource.MUTED -> "MIC MUTED"
        snapshot.activeMic == MicSource.TV -> "TV MIC"
        snapshot.activeMic == MicSource.AUTO -> "AUTO MIC"
        else -> "PHONE MIC"
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(if (compactOverlay) 28.dp else 24.dp),
        color = Color.Transparent,
        border = BorderStroke(1.dp, accent.copy(alpha = if (snapshot.state.isActiveOverlayState) 0.65f else 0.30f))
    ) {
        Column(
            modifier = Modifier
                .background(
                    Brush.linearGradient(
                        colors = listOf(
                            Color(0xDC0F344C),
                            Color(0xCC0A2236),
                            Color(0xE0071828)
                        )
                    )
                )
                .padding(if (compactOverlay) 18.dp else 16.dp),
            verticalArrangement = Arrangement.spacedBy(if (compactOverlay) 10.dp else 12.dp)
        ) {
            // Top bar: brand label + state indicator + sync/mic badges
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(accent)
                    )
                    Text(
                        text = "SEA FLOW  ·  $stateLabel",
                        color = accent,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    StatusChip(
                        text = micLabel,
                        color = if (snapshot.micMuted || snapshot.activeMic == MicSource.MUTED) {
                            SeaflowColors.Warning
                        } else {
                            SeaflowColors.AquaSoft
                        }
                    )
                    if (!compactOverlay) {
                        StatusChip(
                            text = if (syncConnected) "SYNCED" else "LOCAL",
                            color = if (syncConnected) SeaflowColors.Success else SeaflowColors.TextMuted
                        )
                    }
                }
            }

            // Center row: animated mascot + live transcript / assistant reply
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SeaflowMascotOrGif(
                    state = snapshot.state,
                    mood = snapshot.mood,
                    audioLevel = snapshot.audioLevel,
                    gifRawResId = gifRawResId,
                    modifier = Modifier.size(if (compactOverlay) 96.dp else 112.dp)
                )

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val primaryText = when {
                        snapshot.state == AssistantState.LISTENING && snapshot.partialTranscript.isNotBlank() ->
                            "“${snapshot.partialTranscript}”"
                        snapshot.state == AssistantState.LISTENING || snapshot.state == AssistantState.WAKE ->
                            "I'm listening…"
                        snapshot.state == AssistantState.PROCESSING && snapshot.finalTranscript.isNotBlank() ->
                            "“${snapshot.finalTranscript}”"
                        snapshot.state == AssistantState.PROCESSING ->
                            "Thinking…"
                        snapshot.assistantText.isNotBlank() ->
                            snapshot.assistantText
                        snapshot.finalTranscript.isNotBlank() ->
                            "“${snapshot.finalTranscript}”"
                        else ->
                            "Say “$wakePhrase” followed by a command."
                    }

                    Text(
                        text = primaryText,
                        color = SeaflowColors.TextPrimary,
                        style = if (compactOverlay) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleSmall,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )

                    if (snapshot.lastAction.isNotBlank()) {
                        Text(
                            text = snapshot.lastAction,
                            color = SeaflowColors.AquaSoft,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    // Audio activity bar during listening / processing / speaking
                    if (snapshot.state.isActiveOverlayState) {
                        AudioActivityBars(
                            level = snapshot.audioLevel,
                            color = accent,
                            isProcessing = snapshot.state == AssistantState.PROCESSING
                        )
                    } else if (!compactOverlay) {
                        Text(
                            text = "Tone: ${moodDisplayLabel(snapshot.mood)} · ${snapshot.moodCaption}",
                            color = SeaflowColors.TextDim,
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusChip(text: String, color: Color) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = color.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, color.copy(alpha = 0.45f))
    ) {
        Text(
            text = text,
            color = color,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}

@Composable
private fun AudioActivityBars(
    level: Float,
    color: Color,
    isProcessing: Boolean
) {
    val transition = rememberInfiniteTransition(label = "activity_bars")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (Math.PI * 2).toFloat(),
        animationSpec = infiniteRepeatable(
            tween(if (isProcessing) 900 else 650, easing = FastOutSlowInEasing),
            RepeatMode.Restart
        ),
        label = "bar_phase"
    )
    val bars = 12
    val effectiveLevel = level.coerceIn(0.18f, 1f)
    Row(
        modifier = Modifier.fillMaxWidth().height(20.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        for (i in 0 until bars) {
            val wave = abs(sin(phase + i * 0.55f))
            val barH = (4f + wave * 15f * effectiveLevel).dp
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .height(barH)
                    .clip(RoundedCornerShape(99.dp))
                    .background(color.copy(alpha = 0.55f + 0.45f * wave))
            )
        }
        Spacer(Modifier.weight(1f))
    }
}

private fun moodDisplayLabel(mood: SeaflowMood): String =
    mood.name.lowercase().replaceFirstChar { it.uppercase() }
