package com.seaflow.shared.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.seaflow.shared.protocol.AssistantState
import kotlin.math.cos
import kotlin.math.sin

/** Animated deep-ocean ambient background shared by Mobile and TV. */
@Composable
fun OceanBackground(
    modifier: Modifier = Modifier,
    activeGlow: Boolean = false,
    content: @Composable BoxScope.() -> Unit
) {
    val transition = rememberInfiniteTransition(label = "ocean_bg")
    val drift by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(9000, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "ocean_drift"
    )
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(SeaflowColors.DeepNavy)
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val glowAlpha = if (activeGlow) 0.24f else 0.14f
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(SeaflowColors.Cyan.copy(alpha = glowAlpha), Color.Transparent),
                    center = Offset(w * (0.20f + drift * 0.25f), h * (0.14f + drift * 0.08f)),
                    radius = w * 0.72f
                ),
                center = Offset(w * (0.20f + drift * 0.25f), h * (0.14f + drift * 0.08f)),
                radius = w * 0.72f
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(SeaflowColors.WaveBlue.copy(alpha = 0.16f), Color.Transparent),
                    center = Offset(w * (0.85f - drift * 0.22f), h * (0.78f - drift * 0.10f)),
                    radius = w * 0.68f
                ),
                center = Offset(w * (0.85f - drift * 0.22f), h * (0.78f - drift * 0.10f)),
                radius = w * 0.68f
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(SeaflowColors.Aqua.copy(alpha = if (activeGlow) 0.18f else 0.08f), Color.Transparent),
                    center = Offset(w * 0.5f, h * 0.45f),
                    radius = w * 0.55f
                ),
                center = Offset(w * 0.5f, h * 0.45f),
                radius = w * 0.55f
            )
        }
        content()
    }
}

/** Translucent glass container with subtle cyan rim. */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    borderColor: Color = SeaflowColors.GlassBorder,
    cornerRadius: Dp = 22.dp,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    content: @Composable BoxScope.() -> Unit
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(cornerRadius),
        color = Color.Transparent,
        border = BorderStroke(1.dp, borderColor)
    ) {
        Box(
            modifier = Modifier
                .background(
                    Brush.linearGradient(
                        listOf(
                            Color(0xB811314B),
                            Color(0xA60B2135),
                            Color(0xC2071828)
                        )
                    )
                )
                .padding(contentPadding),
            content = content
        )
    }
}

/**
 * Spring-animated tactile button with haptic feedback AND crisp D-pad focus
 * scaling + luminous border (feels amazing on both Phone touch & Android TV remote!).
 */
@Composable
fun TactileButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    accent: Color = SeaflowColors.Cyan,
    filled: Boolean = true,
    haptics: SeaflowHaptics? = null,
    cornerRadius: Dp = 16.dp,
    minHeight: Dp = 46.dp,
    fontSizeSp: Float = 14f,
    subtitle: String? = null
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val focused by interactionSource.collectIsFocusedAsState()

    val scale by animateFloatAsState(
        targetValue = when {
            !enabled -> 1f
            pressed -> 0.93f
            focused -> 1.05f
            else -> 1f
        },
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "btn_scale"
    )
    val borderWidth by animateDpAsState(
        targetValue = if (focused) 2.5.dp else 1.dp,
        label = "btn_border_w"
    )
    val bgColor by animateColorAsState(
        targetValue = when {
            !enabled -> Color(0x441B2B3C)
            filled && pressed -> accent.copy(alpha = 0.85f)
            filled && focused -> accent
            filled -> accent.copy(alpha = 0.92f)
            focused -> accent.copy(alpha = 0.24f)
            pressed -> accent.copy(alpha = 0.30f)
            else -> Color(0x990D243A)
        },
        label = "btn_bg"
    )
    val contentColor = when {
        !enabled -> SeaflowColors.TextDim
        filled -> SeaflowColors.DeepNavy
        focused -> SeaflowColors.TextPrimary
        else -> SeaflowColors.TextPrimary
    }
    val borderColor = when {
        !enabled -> Color(0x33405568)
        focused -> SeaflowColors.AquaSoft
        filled -> accent.copy(alpha = 0.9f)
        else -> accent.copy(alpha = 0.45f)
    }

    Surface(
        modifier = modifier
            .scale(scale)
            .clip(RoundedCornerShape(cornerRadius))
            .clickable(
                enabled = enabled,
                interactionSource = interactionSource,
                indication = null,
                onClick = {
                    haptics?.tap()
                    onClick()
                }
            ),
        shape = RoundedCornerShape(cornerRadius),
        color = bgColor,
        border = BorderStroke(borderWidth, borderColor)
    ) {
        Column(
            modifier = Modifier
                .padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text = text,
                color = contentColor,
                fontSize = fontSizeSp.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    color = contentColor.copy(alpha = 0.78f),
                    style = MaterialTheme.typography.labelSmall,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

/** Hero animated Push-to-Talk Voice Orb with sonar rings, orbital processing arcs & haptics. */
@Composable
fun VoiceOrbButton(
    state: AssistantState,
    audioLevel: Float,
    wakeModeOn: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 116.dp,
    haptics: SeaflowHaptics? = null
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.90f else if (state == AssistantState.LISTENING) 1.06f else 1f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy),
        label = "orb_scale"
    )
    val transition = rememberInfiniteTransition(label = "orb_anim")
    val pulse by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            tween(if (state.isActiveOverlayState) 950 else 2200, easing = FastOutSlowInEasing),
            RepeatMode.Restart
        ),
        label = "orb_pulse"
    )
    val spin by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(1500, easing = LinearEasing), RepeatMode.Restart),
        label = "orb_spin"
    )

    val coreColor = when (state) {
        AssistantState.LISTENING, AssistantState.WAKE -> SeaflowColors.Aqua
        AssistantState.PROCESSING -> SeaflowColors.WaveBlue
        AssistantState.SPEAKING -> SeaflowColors.Cyan
        AssistantState.ERROR -> SeaflowColors.Error
        AssistantState.STANDBY -> if (wakeModeOn) SeaflowColors.Aqua else SeaflowColors.Cyan
    }

    Box(
        modifier = modifier
            .size(size + 36.dp)
            .scale(scale)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = {
                    haptics?.listeningStart()
                    onClick()
                }
            ),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val c = center
            val baseR = size.toPx() / 2f
            val levelBoost = audioLevel.coerceIn(0f, 1f) * 14f

            // Expanding sonar ring
            if (state.isActiveOverlayState || wakeModeOn) {
                val r1 = baseR + pulse * (if (state.isActiveOverlayState) 30f else 18f) + levelBoost
                drawCircle(
                    color = coreColor.copy(alpha = (1f - pulse) * 0.55f),
                    radius = r1,
                    center = c,
                    style = Stroke(width = 3f)
                )
            }
            if (state == AssistantState.PROCESSING) {
                drawArc(
                    color = SeaflowColors.AquaSoft,
                    startAngle = spin,
                    sweepAngle = 110f,
                    useCenter = false,
                    topLeft = Offset(c.x - baseR - 10f, c.y - baseR - 10f),
                    size = androidx.compose.ui.geometry.Size((baseR + 10f) * 2, (baseR + 10f) * 2),
                    style = Stroke(width = 5f, cap = StrokeCap.Round)
                )
            }
            // Outer glow
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(coreColor.copy(alpha = 0.42f), Color.Transparent),
                    center = c,
                    radius = baseR + 24f + levelBoost
                ),
                radius = baseR + 24f + levelBoost,
                center = c
            )
            // Core orb
            drawCircle(
                brush = Brush.linearGradient(
                    colors = listOf(SeaflowColors.AquaSoft, coreColor, Color(0xFF0A6D8C)),
                    start = Offset(c.x - baseR, c.y - baseR),
                    end = Offset(c.x + baseR, c.y + baseR)
                ),
                radius = baseR,
                center = c
            )
            drawCircle(
                color = Color(0xAAFFFFFF),
                radius = baseR,
                center = c,
                style = Stroke(width = 2f)
            )
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = when (state) {
                    AssistantState.LISTENING, AssistantState.WAKE -> "🎙"
                    AssistantState.PROCESSING -> "◌"
                    AssistantState.SPEAKING -> "♪"
                    AssistantState.ERROR -> "!"
                    AssistantState.STANDBY -> "🎙"
                },
                fontSize = 30.sp,
                color = SeaflowColors.DeepNavy
            )
            Text(
                text = when (state) {
                    AssistantState.LISTENING, AssistantState.WAKE -> "LISTENING"
                    AssistantState.PROCESSING -> "THINKING"
                    AssistantState.SPEAKING -> "SPEAKING"
                    AssistantState.ERROR -> "RETRY"
                    AssistantState.STANDBY -> "TAP TO SPEAK"
                },
                fontSize = 10.sp,
                fontWeight = FontWeight.ExtraBold,
                color = SeaflowColors.DeepNavy
            )
        }
    }
}

/** Tactile circular D-Pad remote wheel with glowing center OK button and haptics. */
@Composable
fun CircularDpad(
    onUp: () -> Unit,
    onDown: () -> Unit,
    onLeft: () -> Unit,
    onRight: () -> Unit,
    onOk: () -> Unit,
    haptics: SeaflowHaptics? = null,
    modifier: Modifier = Modifier
) {
    val wheelSize = 216.dp
    Box(
        modifier = modifier
            .size(wheelSize)
            .clip(CircleShape)
            .background(
                Brush.radialGradient(
                    listOf(Color(0xFF173D5C), Color(0xFF0C2338), Color(0xFF071626))
                )
            ),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawCircle(
                color = SeaflowColors.Cyan.copy(alpha = 0.40f),
                style = Stroke(width = 2.5f)
            )
            // Subtle directional divider ticks
            val rIn = size.minDimension * 0.28f
            val rOut = size.minDimension * 0.46f
            listOf(45.0, 135.0, 225.0, 315.0).forEach { deg ->
                val rad = Math.toRadians(deg)
                drawLine(
                    color = SeaflowColors.AquaSoft.copy(alpha = 0.16f),
                    start = Offset(center.x + cos(rad).toFloat() * rIn, center.y + sin(rad).toFloat() * rIn),
                    end = Offset(center.x + cos(rad).toFloat() * rOut, center.y + sin(rad).toFloat() * rOut),
                    strokeWidth = 2f
                )
            }
        }
        DpadSegment("▲", Modifier.align(Alignment.TopCenter).padding(top = 14.dp), haptics, onUp)
        DpadSegment("▼", Modifier.align(Alignment.BottomCenter).padding(bottom = 14.dp), haptics, onDown)
        DpadSegment("◀", Modifier.align(Alignment.CenterStart).padding(start = 16.dp), haptics, onLeft)
        DpadSegment("▶", Modifier.align(Alignment.CenterEnd).padding(end = 16.dp), haptics, onRight)

        // Glowing center OK button
        val okSource = remember { MutableInteractionSource() }
        val okPressed by okSource.collectIsPressedAsState()
        val okScale by animateFloatAsState(
            targetValue = if (okPressed) 0.88f else 1f,
            animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy),
            label = "ok_scale"
        )
        Surface(
            modifier = Modifier
                .size(74.dp)
                .scale(okScale)
                .clip(CircleShape)
                .clickable(
                    interactionSource = okSource,
                    indication = null,
                    onClick = {
                        haptics?.heavy()
                        onOk()
                    }
                ),
            shape = CircleShape,
            color = if (okPressed) SeaflowColors.Aqua else SeaflowColors.Cyan,
            border = BorderStroke(2.dp, SeaflowColors.AquaSoft)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    "OK",
                    color = SeaflowColors.DeepNavy,
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 18.sp
                )
            }
        }
    }
}

@Composable
private fun DpadSegment(
    symbol: String,
    modifier: Modifier,
    haptics: SeaflowHaptics?,
    onClick: () -> Unit
) {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.82f else 1f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy),
        label = "dpad_scale"
    )
    Box(
        modifier = modifier
            .size(54.dp)
            .scale(scale)
            .clip(CircleShape)
            .background(if (pressed) SeaflowColors.Cyan.copy(alpha = 0.30f) else Color.Transparent)
            .clickable(
                interactionSource = src,
                indication = null,
                onClick = {
                    haptics?.dpad()
                    onClick()
                }
            ),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = symbol,
            color = if (pressed) SeaflowColors.AquaSoft else SeaflowColors.TextPrimary,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

/** Crisp pill indicator showing real live connection / ping / error state. */
@Composable
fun ConnectionPill(
    label: String,
    color: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(999.dp),
        color = color.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, color.copy(alpha = 0.55f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(color)
            )
            Text(
                text = label,
                color = color,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}
