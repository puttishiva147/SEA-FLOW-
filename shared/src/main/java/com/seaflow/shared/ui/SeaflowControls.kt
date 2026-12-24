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

/** Clean architectural white/porcelain background with ultra-subtle ambient teal/coral light. */
@Composable
fun OceanBackground(
    modifier: Modifier = Modifier,
    activeGlow: Boolean = false,
    content: @Composable BoxScope.() -> Unit
) {
    val transition = rememberInfiniteTransition(label = "surface_ambient")
    val drift by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(11000, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "ambient_drift"
    )
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(SeaflowColors.Background)
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        SeaflowColors.Teal.copy(alpha = if (activeGlow) 0.08f else 0.045f),
                        Color.Transparent
                    ),
                    center = Offset(w * (0.12f + drift * 0.18f), h * (0.06f + drift * 0.05f)),
                    radius = w * 0.65f
                ),
                center = Offset(w * (0.12f + drift * 0.18f), h * (0.06f + drift * 0.05f)),
                radius = w * 0.65f
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        SeaflowColors.Coral.copy(alpha = if (activeGlow) 0.055f else 0.03f),
                        Color.Transparent
                    ),
                    center = Offset(w * (0.92f - drift * 0.15f), h * (0.85f - drift * 0.06f)),
                    radius = w * 0.55f
                ),
                center = Offset(w * (0.92f - drift * 0.15f), h * (0.85f - drift * 0.06f)),
                radius = w * 0.55f
            )
        }
        content()
    }
}

/** Crisp elevated white product card with subtle border & depth. */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    borderColor: Color = SeaflowColors.Border,
    cornerRadius: Dp = 20.dp,
    elevation: Dp = 2.dp,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    content: @Composable BoxScope.() -> Unit
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(cornerRadius),
        color = SeaflowColors.Surface,
        shadowElevation = elevation,
        border = BorderStroke(1.dp, borderColor)
    ) {
        Box(modifier = Modifier.padding(contentPadding), content = content)
    }
}

/**
 * Tactile consumer-electronics button with spring press scale, haptics,
 * AND high-contrast D-pad focus elevation + teal outline on Android TV.
 */
@Composable
fun TactileButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    accent: Color = SeaflowColors.Charcoal,
    filled: Boolean = true,
    haptics: SeaflowHaptics? = null,
    cornerRadius: Dp = 14.dp,
    minHeight: Dp = 44.dp,
    fontSizeSp: Float = 14f,
    subtitle: String? = null
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val focused by interactionSource.collectIsFocusedAsState()

    val scale by animateFloatAsState(
        targetValue = when {
            !enabled -> 1f
            pressed -> 0.94f
            focused -> 1.045f
            else -> 1f
        },
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
        label = "btn_scale"
    )
    val borderWidth by animateDpAsState(targetValue = if (focused) 2.5.dp else 1.dp, label = "btn_bw")
    val elevation by animateDpAsState(targetValue = if (focused) 6.dp else if (filled) 2.dp else 0.dp, label = "btn_el")

    val bgColor by animateColorAsState(
        targetValue = when {
            !enabled -> SeaflowColors.SurfaceSubtle
            filled && pressed -> accent.copy(alpha = 0.85f)
            filled -> accent
            focused -> accent.copy(alpha = 0.12f)
            pressed -> accent.copy(alpha = 0.14f)
            else -> SeaflowColors.Surface
        },
        label = "btn_bg"
    )
    val contentColor = when {
        !enabled -> SeaflowColors.SubtleText
        filled -> Color.White
        else -> accent
    }
    val borderColor = when {
        !enabled -> SeaflowColors.Border
        focused -> SeaflowColors.Teal
        filled -> accent
        else -> SeaflowColors.BorderStrong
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
        shadowElevation = elevation,
        border = BorderStroke(borderWidth, borderColor)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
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

/** Minimalist studio Push-to-Talk Voice Orb (Charcoal standby, Coral active mic, Teal speaking). */
@Composable
fun VoiceOrbButton(
    state: AssistantState,
    audioLevel: Float,
    wakeModeOn: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 104.dp,
    haptics: SeaflowHaptics? = null
) {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.91f else if (state == AssistantState.LISTENING) 1.05f else 1f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy),
        label = "orb_scale"
    )
    val transition = rememberInfiniteTransition(label = "orb_anim")
    val pulse by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            tween(if (state.isActiveOverlayState) 900 else 2200, easing = FastOutSlowInEasing),
            RepeatMode.Restart
        ),
        label = "orb_pulse"
    )
    val spin by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(1400, easing = LinearEasing), RepeatMode.Restart),
        label = "orb_spin"
    )

    val coreColor = when (state) {
        AssistantState.LISTENING, AssistantState.WAKE -> SeaflowColors.Coral
        AssistantState.PROCESSING -> SeaflowColors.Amber
        AssistantState.SPEAKING -> SeaflowColors.Teal
        AssistantState.ERROR -> SeaflowColors.Coral
        AssistantState.STANDBY -> if (wakeModeOn) SeaflowColors.Teal else SeaflowColors.Charcoal
    }

    Box(
        modifier = modifier
            .size(size + 40.dp)
            .scale(scale)
            .clickable(
                interactionSource = src,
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

            if (state.isActiveOverlayState || wakeModeOn) {
                val r1 = baseR + pulse * (if (state.isActiveOverlayState) 30f else 16f) + levelBoost
                drawCircle(
                    color = coreColor.copy(alpha = (1f - pulse) * 0.42f),
                    radius = r1,
                    center = c,
                    style = Stroke(width = 3f)
                )
            }
            if (state == AssistantState.PROCESSING) {
                drawArc(
                    color = SeaflowColors.Teal,
                    startAngle = spin,
                    sweepAngle = 110f,
                    useCenter = false,
                    topLeft = Offset(c.x - baseR - 10f, c.y - baseR - 10f),
                    size = androidx.compose.ui.geometry.Size((baseR + 10f) * 2, (baseR + 10f) * 2),
                    style = Stroke(width = 5f, cap = StrokeCap.Round)
                )
            }
            drawCircle(color = coreColor.copy(alpha = 0.10f), radius = baseR + 12f + levelBoost, center = c)
            drawCircle(color = coreColor, radius = baseR, center = c)
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = when (state) {
                    AssistantState.LISTENING, AssistantState.WAKE -> "●"
                    AssistantState.PROCESSING -> "◌"
                    AssistantState.SPEAKING -> "≈"
                    AssistantState.ERROR -> "!"
                    AssistantState.STANDBY -> "◎"
                },
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White
            )
            Text(
                text = when (state) {
                    AssistantState.LISTENING, AssistantState.WAKE -> "LISTENING"
                    AssistantState.PROCESSING -> "SENDING"
                    AssistantState.SPEAKING -> "SPEAKING"
                    AssistantState.ERROR -> "RETRY"
                    AssistantState.STANDBY -> "SPEAK"
                },
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.sp,
                color = Color.White
            )
        }
    }
}

/** Precision white porcelain D-Pad wheel with tactile Charcoal OK button & haptics. */
@Composable
fun CircularDpad(
    onUp: () -> Unit,
    onDown: () -> Unit,
    onLeft: () -> Unit,
    onRight: () -> Unit,
    onOk: () -> Unit,
    enabled: Boolean = true,
    haptics: SeaflowHaptics? = null,
    modifier: Modifier = Modifier
) {
    val wheelSize = 224.dp
    Surface(
        modifier = modifier.size(wheelSize),
        shape = CircleShape,
        color = SeaflowColors.Surface,
        shadowElevation = 6.dp,
        border = BorderStroke(1.dp, SeaflowColors.Border)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                drawCircle(
                    color = SeaflowColors.SurfaceSubtle,
                    radius = size.minDimension * 0.44f,
                    style = Stroke(width = 1.5f)
                )
                val rIn = size.minDimension * 0.25f
                val rOut = size.minDimension * 0.46f
                listOf(45.0, 135.0, 225.0, 315.0).forEach { deg ->
                    val rad = Math.toRadians(deg)
                    drawLine(
                        color = SeaflowColors.Border,
                        start = Offset(center.x + cos(rad).toFloat() * rIn, center.y + sin(rad).toFloat() * rIn),
                        end = Offset(center.x + cos(rad).toFloat() * rOut, center.y + sin(rad).toFloat() * rOut),
                        strokeWidth = 2f
                    )
                }
            }
            DpadSegment("▲", Modifier.align(Alignment.TopCenter).padding(top = 14.dp), enabled, haptics, onUp)
            DpadSegment("▼", Modifier.align(Alignment.BottomCenter).padding(bottom = 14.dp), enabled, haptics, onDown)
            DpadSegment("◀", Modifier.align(Alignment.CenterStart).padding(start = 16.dp), enabled, haptics, onLeft)
            DpadSegment("▶", Modifier.align(Alignment.CenterEnd).padding(end = 16.dp), enabled, haptics, onRight)

            val okSource = remember { MutableInteractionSource() }
            val okPressed by okSource.collectIsPressedAsState()
            val okScale by animateFloatAsState(
                targetValue = if (okPressed && enabled) 0.90f else 1f,
                animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy),
                label = "ok_scale"
            )
            Surface(
                modifier = Modifier
                    .size(78.dp)
                    .scale(okScale)
                    .clip(CircleShape)
                    .clickable(
                        enabled = enabled,
                        interactionSource = okSource,
                        indication = null,
                        onClick = {
                            haptics?.heavy()
                            onOk()
                        }
                    ),
                shape = CircleShape,
                color = if (!enabled) SeaflowColors.SurfaceSubtle else if (okPressed) SeaflowColors.Teal else SeaflowColors.Charcoal,
                shadowElevation = if (enabled) 4.dp else 0.dp
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        "OK",
                        color = if (enabled) Color.White else SeaflowColors.SubtleText,
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp,
                        letterSpacing = 1.sp
                    )
                }
            }
        }
    }
}

@Composable
private fun DpadSegment(
    symbol: String,
    modifier: Modifier,
    enabled: Boolean,
    haptics: SeaflowHaptics?,
    onClick: () -> Unit
) {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) 0.84f else 1f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy),
        label = "dpad_scale"
    )
    Box(
        modifier = modifier
            .size(56.dp)
            .scale(scale)
            .clip(CircleShape)
            .background(if (pressed && enabled) SeaflowColors.TealSoft else Color.Transparent)
            .clickable(
                enabled = enabled,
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
            color = if (!enabled) SeaflowColors.SubtleText else if (pressed) SeaflowColors.Teal else SeaflowColors.Charcoal,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

/** Crisp status pill indicator for real connection, ping, and capability states. */
@Composable
fun ConnectionPill(
    label: String,
    color: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(999.dp),
        color = color.copy(alpha = 0.10f),
        border = BorderStroke(1.dp, color.copy(alpha = 0.32f))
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
