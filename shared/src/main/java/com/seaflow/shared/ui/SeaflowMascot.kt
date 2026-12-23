package com.seaflow.shared.ui

import android.graphics.ImageDecoder
import android.graphics.Movie
import android.graphics.drawable.AnimatedImageDrawable
import android.os.Build
import android.widget.ImageView
import androidx.annotation.RawRes
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.seaflow.shared.protocol.AssistantState
import com.seaflow.shared.protocol.SeaflowMood
import kotlin.math.cos
import kotlin.math.sin

/**
 * Displays an official bundled mascot GIF when [gifRawResId] is provided and valid,
 * otherwise renders SEA FLOW's state-driven animated droplet mascot.
 *
 * This lets official GIF assets drop in seamlessly on both Phone and TV without
 * inventing placeholder raster files or relying on third-party image libraries.
 */
@Composable
fun SeaflowMascotOrGif(
    state: AssistantState,
    mood: SeaflowMood,
    audioLevel: Float = 0f,
    @RawRes gifRawResId: Int? = null,
    modifier: Modifier = Modifier
) {
    if (gifRawResId != null && gifRawResId != 0 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        AndroidView(
            modifier = modifier.size(140.dp),
            factory = { ctx ->
                ImageView(ctx).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    runCatching {
                        val source = ImageDecoder.createSource(ctx.resources, gifRawResId)
                        val drawable = ImageDecoder.decodeDrawable(source)
                        setImageDrawable(drawable)
                        if (drawable is AnimatedImageDrawable) drawable.start()
                    }
                }
            },
            update = { view ->
                val drawable = view.drawable
                if (drawable is AnimatedImageDrawable) {
                    if (state.isActiveOverlayState && !drawable.isRunning) drawable.start()
                }
            }
        )
    } else if (gifRawResId != null && gifRawResId != 0) {
        @Suppress("DEPRECATION")
        AndroidView(
            modifier = modifier.size(140.dp),
            factory = { ctx ->
                object : android.view.View(ctx) {
                    private val movie: Movie? = runCatching {
                        ctx.resources.openRawResource(gifRawResId).use { Movie.decodeStream(it) }
                    }.getOrNull()
                    private var startTime = android.os.SystemClock.uptimeMillis()

                    override fun onDraw(canvas: android.graphics.Canvas) {
                        val m = movie ?: return
                        val dur = m.duration().takeIf { it > 0 } ?: 1000
                        val rel = ((android.os.SystemClock.uptimeMillis() - startTime) % dur).toInt()
                        m.setTime(rel)
                        val scaleX = width.toFloat() / m.width().coerceAtLeast(1)
                        val scaleY = height.toFloat() / m.height().coerceAtLeast(1)
                        val scale = minOf(scaleX, scaleY)
                        canvas.save()
                        canvas.translate((width - m.width() * scale) / 2f, (height - m.height() * scale) / 2f)
                        canvas.scale(scale, scale)
                        m.draw(canvas, 0f, 0f)
                        canvas.restore()
                        invalidate()
                    }
                }
            }
        )
    } else {
        SeaflowMascot(
            state = state,
            mood = mood,
            audioLevel = audioLevel,
            modifier = modifier
        )
    }
}

/**
 * State-driven SEA FLOW droplet mascot inspired by the original SEA FLOW character artwork.
 * Supports STANDBY, WAKE, LISTENING, PROCESSING, SPEAKING, and ERROR animations plus
 * vocal-delivery mood expressions and live amplitude-driven mouth motion.
 */
@Composable
fun SeaflowMascot(
    state: AssistantState,
    mood: SeaflowMood,
    audioLevel: Float = 0f,
    modifier: Modifier = Modifier
) {
    val isListening = state == AssistantState.LISTENING || state == AssistantState.WAKE
    val isProcessing = state == AssistantState.PROCESSING
    val isSpeaking = state == AssistantState.SPEAKING
    val isError = state == AssistantState.ERROR
    val clampedLevel = audioLevel.coerceIn(0f, 1f)

    val motion = rememberInfiniteTransition(label = "seaflow_mascot_motion")
    val floatY by motion.animateFloat(
        initialValue = if (state == AssistantState.WAKE) -6f else -3f,
        targetValue = if (state == AssistantState.WAKE) 3f else 3f,
        animationSpec = infiniteRepeatable(
            tween(if (state == AssistantState.WAKE) 520 else 1750, easing = FastOutSlowInEasing),
            RepeatMode.Reverse
        ),
        label = "floatY"
    )
    val pulse by motion.animateFloat(
        initialValue = 0.97f,
        targetValue = when {
            state == AssistantState.WAKE -> 1.07f
            isListening -> 1.045f + clampedLevel * 0.04f
            isSpeaking -> 1.02f + clampedLevel * 0.03f
            else -> 1.015f
        },
        animationSpec = infiniteRepeatable(
            tween(if (isListening || state == AssistantState.WAKE) 640 else 1850),
            RepeatMode.Reverse
        ),
        label = "pulse"
    )
    val spinDeg by motion.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            tween(if (isProcessing) 1400 else 5000, easing = LinearEasing),
            RepeatMode.Restart
        ),
        label = "spin"
    )
    val mouthWave by motion.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            tween(180, easing = FastOutSlowInEasing),
            RepeatMode.Reverse
        ),
        label = "mouthWave"
    )

    val bodyTopColor = when {
        isError -> Color(0xFFFFB27D)
        isProcessing -> Color(0xFF83C9FF)
        else -> Color(0xFF65E6D1)
    }
    val bodyMidColor = when {
        isError -> Color(0xFFE06D6D)
        isProcessing -> Color(0xFF3188E5)
        else -> Color(0xFF21A9A7)
    }
    val bodyBottomColor = when {
        isError -> Color(0xFF912F40)
        isProcessing -> Color(0xFF164A9E)
        else -> Color(0xFF087E8B)
    }
    val ringColor = when {
        isError -> SeaflowColors.Error
        isProcessing -> SeaflowColors.WaveBlue
        isSpeaking -> SeaflowColors.Cyan
        else -> SeaflowColors.Aqua
    }

    Canvas(modifier = modifier.size(144.dp)) {
        val s = size.minDimension / 150f
        val cx = size.width / 2f
        val cy = size.height / 2f + floatY * s
        val scale = pulse * s
        fun p(x: Float, y: Float) = Offset(cx + x * scale, cy + y * scale)

        // Outer state rings / particle aura
        when {
            state == AssistantState.WAKE || isListening -> {
                val expand = clampedLevel * 12f * s
                drawCircle(
                    color = ringColor.copy(alpha = 0.22f + clampedLevel * 0.28f),
                    radius = 66f * scale + expand,
                    center = Offset(cx, cy),
                    style = Stroke(2.5f * s)
                )
                drawCircle(
                    color = ringColor.copy(alpha = 0.14f),
                    radius = 74f * scale + expand * 0.6f,
                    center = Offset(cx, cy),
                    style = Stroke(1.5f * s)
                )
                val dotCount = 28
                for (i in 0 until dotCount) {
                    val angle = Math.toRadians(i * (360.0 / dotCount) + spinDeg * 0.4)
                    val radius = (69f + clampedLevel * 8f + sin(angle * 3.0).toFloat() * 2.5f) * scale
                    val dotAlpha = 0.45f + 0.55f * ((sin(angle + spinDeg * 0.05) + 1.0) / 2.0).toFloat()
                    drawCircle(
                        color = ringColor.copy(alpha = dotAlpha.coerceIn(0.2f, 1f)),
                        radius = (1.5f + clampedLevel * 1.1f) * scale,
                        center = Offset(
                            cx + cos(angle).toFloat() * radius,
                            cy + sin(angle).toFloat() * radius
                        )
                    )
                }
            }
            isProcessing -> {
                val arcSize = Size(134f * scale, 134f * scale)
                val topLeft = Offset(cx - arcSize.width / 2f, cy - arcSize.height / 2f)
                drawArc(
                    color = SeaflowColors.Cyan,
                    startAngle = spinDeg,
                    sweepAngle = 110f,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = 3.2f * s, cap = StrokeCap.Round)
                )
                drawArc(
                    color = SeaflowColors.WaveBlue.copy(alpha = 0.65f),
                    startAngle = spinDeg + 180f,
                    sweepAngle = 90f,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = 2.6f * s, cap = StrokeCap.Round)
                )
            }
            isSpeaking -> {
                val speakRadius = (64f + (clampedLevel.takeIf { it > 0.04f } ?: mouthWave) * 9f) * scale
                drawCircle(
                    color = ringColor.copy(alpha = 0.30f),
                    radius = speakRadius,
                    center = Offset(cx, cy),
                    style = Stroke(2.8f * s)
                )
            }
            isError -> {
                drawCircle(
                    color = SeaflowColors.Error.copy(alpha = 0.32f),
                    radius = 65f * scale,
                    center = Offset(cx, cy),
                    style = Stroke(2.8f * s)
                )
            }
        }

        // Droplet silhouette echoing SEA FLOW's original mascot character
        val droplet = Path().apply {
            moveTo(cx, cy - 57f * scale)
            cubicTo(
                cx + 10f * scale, cy - 63f * scale,
                cx + 31f * scale, cy - 72f * scale,
                cx + 34f * scale, cy - 59f * scale
            )
            cubicTo(
                cx + 13f * scale, cy - 48f * scale,
                cx + 22f * scale, cy - 32f * scale,
                cx + 35f * scale, cy - 15f * scale
            )
            cubicTo(
                cx + 56f * scale, cy + 14f * scale,
                cx + 46f * scale, cy + 50f * scale,
                cx + 15f * scale, cy + 59f * scale
            )
            cubicTo(
                cx - 17f * scale, cy + 69f * scale,
                cx - 51f * scale, cy + 45f * scale,
                cx - 49f * scale, cy + 10f * scale
            )
            cubicTo(
                cx - 48f * scale, cy - 17f * scale,
                cx - 28f * scale, cy - 39f * scale,
                cx, cy - 57f * scale
            )
            close()
        }
        drawPath(
            path = droplet,
            brush = Brush.linearGradient(
                colors = listOf(bodyTopColor, bodyMidColor, bodyBottomColor),
                start = Offset(cx - 35f * scale, cy - 60f * scale),
                end = Offset(cx + 38f * scale, cy + 62f * scale)
            )
        )
        drawPath(
            path = droplet,
            color = Color(0x77A8FFF4),
            style = Stroke(2f * scale)
        )

        // Subtle specular highlight
        drawOval(
            color = Color(0x38FFFFFF),
            topLeft = p(-30f, -31f),
            size = Size(14f * scale, 22f * scale)
        )

        // Eyes & mood-driven expression
        val eyeYOffset = if (isProcessing) -5f else -2f
        val eyeXShift = if (isProcessing) sin(Math.toRadians(spinDeg.toDouble())).toFloat() * 3.5f else 0f
        val eyeColor = Color(0xFFF4FFFC)
        val browColor = Color(0xFF063B43)
        val leftEye = p(-17f + eyeXShift, eyeYOffset)
        val rightEye = p(17f + eyeXShift, eyeYOffset)
        val blink = mood == SeaflowMood.SLEEPY && !isListening && !isSpeaking && !isError

        if (blink) {
            drawLine(eyeColor, p(-24f, -3f), p(-10f, -3f), 2.7f * scale, StrokeCap.Round)
            drawLine(eyeColor, p(10f, -3f), p(24f, -3f), 2.7f * scale, StrokeCap.Round)
        } else {
            val eyeH = when {
                state == AssistantState.WAKE -> 18f
                mood == SeaflowMood.HAPPY || mood == SeaflowMood.ENERGETIC -> 15f
                else -> 16f
            }
            drawOval(
                eyeColor,
                topLeft = Offset(leftEye.x - 4.6f * scale, leftEye.y - (eyeH / 2f) * scale),
                size = Size(9.2f * scale, eyeH * scale)
            )
            drawOval(
                eyeColor,
                topLeft = Offset(rightEye.x - 4.6f * scale, rightEye.y - (eyeH / 2f) * scale),
                size = Size(9.2f * scale, eyeH * scale)
            )
        }

        when {
            isError || mood == SeaflowMood.FRUSTRATED -> {
                drawLine(browColor, p(-25f, -16f), p(-10f, -11f), 2.6f * scale, StrokeCap.Round)
                drawLine(browColor, p(10f, -11f), p(25f, -16f), 2.6f * scale, StrokeCap.Round)
            }
            mood == SeaflowMood.CONCERNED -> {
                drawLine(browColor, p(-25f, -12f), p(-10f, -16f), 2.3f * scale, StrokeCap.Round)
                drawLine(browColor, p(10f, -16f), p(25f, -12f), 2.3f * scale, StrokeCap.Round)
            }
            mood == SeaflowMood.GENTLE || mood == SeaflowMood.SLEEPY -> {
                drawLine(browColor, p(-24f, -13f), p(-11f, -15f), 2.1f * scale, StrokeCap.Round)
                drawLine(browColor, p(11f, -15f), p(24f, -13f), 2.1f * scale, StrokeCap.Round)
            }
            else -> {
                drawLine(browColor, p(-25f, -16f), p(-10f, -13f), 2.5f * scale, StrokeCap.Round)
                drawLine(browColor, p(10f, -13f), p(25f, -16f), 2.5f * scale, StrokeCap.Round)
            }
        }

        // Mouth driven by live amplitude while speaking, or mood expression otherwise.
        val mouthOpenFactor = if (isSpeaking) {
            if (clampedLevel > 0.04f) clampedLevel else mouthWave * 0.8f
        } else {
            0f
        }

        if (isSpeaking && mouthOpenFactor > 0.15f) {
            val w = (16f + mouthOpenFactor * 8f) * scale
            val h = (6f + mouthOpenFactor * 12f) * scale
            drawOval(
                color = browColor,
                topLeft = Offset(cx - w / 2f, cy + 20f * scale - h / 2f),
                size = Size(w, h)
            )
            drawOval(
                color = Color(0x668DFFF0),
                topLeft = Offset(cx - w / 2f, cy + 20f * scale - h / 2f),
                size = Size(w, h),
                style = Stroke(1.3f * scale)
            )
        } else {
            val mouth = Path().apply {
                when {
                    isError || mood == SeaflowMood.FRUSTRATED || mood == SeaflowMood.CONCERNED -> {
                        moveTo(p(-12f, 27f).x, p(-12f, 27f).y)
                        quadraticTo(p(0f, 16f).x, p(0f, 16f).y, p(12f, 27f).x, p(12f, 27f).y)
                    }
                    isProcessing -> {
                        moveTo(p(-10f, 23f).x, p(-10f, 23f).y)
                        quadraticTo(p(0f, 25f).x, p(0f, 25f).y, p(10f, 21f).x, p(10f, 21f).y)
                    }
                    mood == SeaflowMood.GENTLE || mood == SeaflowMood.SLEEPY -> {
                        moveTo(p(-12f, 21f).x, p(-12f, 21f).y)
                        quadraticTo(p(0f, 27f).x, p(0f, 27f).y, p(12f, 21f).x, p(12f, 21f).y)
                    }
                    else -> {
                        moveTo(p(-13f, 19f).x, p(-13f, 19f).y)
                        quadraticTo(p(0f, 33f).x, p(0f, 33f).y, p(13f, 19f).x, p(13f, 19f).y)
                    }
                }
            }
            drawPath(mouth, browColor, style = Stroke(width = 3f * scale, cap = StrokeCap.Round))
        }

        // Flowing waterline inside droplet base
        val wave = Path().apply {
            moveTo(p(-39f, 37f).x, p(-39f, 37f).y)
            cubicTo(p(-20f, 48f).x, p(-20f, 48f).y, p(-7f, 32f).x, p(-7f, 32f).y, p(8f, 39f).x, p(8f, 39f).y)
            cubicTo(p(22f, 46f).x, p(22f, 46f).y, p(32f, 37f).x, p(32f, 37f).y, p(42f, 38f).x, p(42f, 38f).y)
        }
        drawPath(wave, Color(0x668DFFF0), style = Stroke(1.6f * scale, cap = StrokeCap.Round))
    }
}
