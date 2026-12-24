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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.seaflow.shared.protocol.AssistantState
import com.seaflow.shared.protocol.AssistantSyncSnapshot
import com.seaflow.shared.protocol.MicSource
import com.seaflow.shared.protocol.SeaflowMood
import kotlin.math.abs
import kotlin.math.sin

/** Clean white architectural assistant activity panel shared by Mobile and TV. */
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
            AssistantState.WAKE, AssistantState.LISTENING -> SeaflowColors.Coral
            AssistantState.PROCESSING -> SeaflowColors.Amber
            AssistantState.SPEAKING -> SeaflowColors.Teal
            AssistantState.ERROR -> SeaflowColors.Coral
            AssistantState.STANDBY -> SeaflowColors.Charcoal
        },
        label = "assistant_accent"
    )

    val stateLabel = when (snapshot.state) {
        AssistantState.STANDBY -> "READY"
        AssistantState.WAKE -> "AWAKE"
        AssistantState.LISTENING -> "LISTENING"
        AssistantState.PROCESSING -> "PROCESSING"
        AssistantState.SPEAKING -> "SPEAKING"
        AssistantState.ERROR -> "ATTENTION"
    }

    val micLabel = when {
        snapshot.micMuted || snapshot.activeMic == MicSource.MUTED -> "MUTED"
        snapshot.activeMic == MicSource.TV -> "TV MIC"
        snapshot.activeMic == MicSource.AUTO -> "AUTO"
        else -> "PHONE MIC"
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(if (compactOverlay) 24.dp else 20.dp),
        color = if (compactOverlay) Color(0xF7FFFFFF) else SeaflowColors.Surface,
        shadowElevation = if (compactOverlay) 10.dp else 3.dp,
        border = BorderStroke(
            width = if (snapshot.state.isActiveOverlayState) 1.5.dp else 1.dp,
            color = if (snapshot.state.isActiveOverlayState) accent.copy(alpha = 0.55f) else SeaflowColors.Border
        )
    ) {
        Column(
            modifier = Modifier.padding(if (compactOverlay) 16.dp else 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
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
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(accent)
                    )
                    Text(
                        text = "ASSISTANT · $stateLabel",
                        color = accent,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.8.sp
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ConnectionPill(
                        label = micLabel,
                        color = if (snapshot.micMuted || snapshot.activeMic == MicSource.MUTED) {
                            SeaflowColors.Amber
                        } else {
                            SeaflowColors.Slate
                        }
                    )
                    if (!compactOverlay) {
                        ConnectionPill(
                            label = if (syncConnected) "SYNCED" else "OFFLINE",
                            color = if (syncConnected) SeaflowColors.Emerald else SeaflowColors.Muted
                        )
                    }
                }
            }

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
                    modifier = Modifier.size(if (compactOverlay) 72.dp else 88.dp)
                )

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    val primaryText = when {
                        snapshot.state == AssistantState.LISTENING && snapshot.partialTranscript.isNotBlank() ->
                            "“${snapshot.partialTranscript}”"
                        snapshot.state == AssistantState.LISTENING || snapshot.state == AssistantState.WAKE ->
                            "Listening for your command…"
                        snapshot.state == AssistantState.PROCESSING && snapshot.finalTranscript.isNotBlank() ->
                            "“${snapshot.finalTranscript}”"
                        snapshot.state == AssistantState.PROCESSING ->
                            "Sending command to TV…"
                        snapshot.assistantText.isNotBlank() ->
                            snapshot.assistantText
                        snapshot.finalTranscript.isNotBlank() ->
                            "“${snapshot.finalTranscript}”"
                        else ->
                            "Tap Speak or say “$wakePhrase”."
                    }

                    Text(
                        text = primaryText,
                        color = SeaflowColors.Charcoal,
                        style = if (compactOverlay) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )

                    if (snapshot.lastAction.isNotBlank()) {
                        Text(
                            text = snapshot.lastAction,
                            color = SeaflowColors.Teal,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    if (snapshot.state.isActiveOverlayState) {
                        AudioActivityBars(
                            level = snapshot.audioLevel,
                            color = accent,
                            isProcessing = snapshot.state == AssistantState.PROCESSING
                        )
                    } else if (!compactOverlay) {
                        Text(
                            text = "${moodDisplayLabel(snapshot.mood)} · ${snapshot.moodCaption}",
                            color = SeaflowColors.Muted,
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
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
            tween(if (isProcessing) 900 else 600, easing = FastOutSlowInEasing),
            RepeatMode.Restart
        ),
        label = "bar_phase"
    )
    val bars = 12
    val effectiveLevel = level.coerceIn(0.22f, 1f)
    Row(
        modifier = Modifier.fillMaxWidth().height(18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        for (i in 0 until bars) {
            val wave = abs(sin(phase + i * 0.55f))
            val barH = (4f + wave * 13f * effectiveLevel).dp
            Box(
                modifier = Modifier
                    .width(3.5.dp)
                    .height(barH)
                    .clip(RoundedCornerShape(99.dp))
                    .background(color.copy(alpha = 0.5f + 0.5f * wave))
            )
        }
        Spacer(Modifier.weight(1f))
    }
}

private fun moodDisplayLabel(mood: SeaflowMood): String =
    mood.name.lowercase().replaceFirstChar { it.uppercase() }
