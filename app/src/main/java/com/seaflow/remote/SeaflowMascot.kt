package com.seaflow.remote

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import kotlin.math.cos
import kotlin.math.sin

/** A state-driven mascot illustration. It deliberately does not play either supplied GIF. */
@Composable
internal fun SeaflowMascot(
    mood: SeaflowMood,
    listening: Boolean,
    speaking: Boolean,
    modifier: Modifier = Modifier
) {
    val motion = rememberInfiniteTransition(label = "seaflow_mascot_motion")
    val floatY by motion.animateFloat(
        initialValue = -2.5f, targetValue = 2.5f,
        animationSpec = infiniteRepeatable(tween(1700, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "float"
    )
    val pulse by motion.animateFloat(
        initialValue = 0.97f, targetValue = if (listening) 1.045f else 1.015f,
        animationSpec = infiniteRepeatable(tween(if (listening) 700 else 1800), RepeatMode.Reverse),
        label = "pulse"
    )
    val mouthOpen by motion.animateFloat(
        initialValue = 0.0f, targetValue = if (speaking) 1.0f else 0.08f,
        animationSpec = infiniteRepeatable(tween(180), RepeatMode.Reverse),
        label = "speech_mouth"
    )

    Canvas(modifier = modifier.size(150.dp)) {
        val s = size.minDimension / 150f
        val cx = size.width / 2f
        val cy = size.height / 2f + floatY * s
        val scale = pulse * s
        fun p(x: Float, y: Float) = Offset(cx + x * scale, cy + y * scale)

        // Soft listening aura; the artwork is redrawn every frame from state.
        if (listening) {
            drawCircle(Color(0x3339DCCB), radius = 68f * scale, center = p(0f, 0f), style = Stroke(2.5f * scale))
            for (i in 0 until 28) {
                val a = i * (Math.PI * 2.0 / 28.0)
                val r = 70f * scale
                drawCircle(Color(0xAA72E8DB), 1.3f * scale,
                    Offset(cx + cos(a).toFloat() * r, cy + sin(a).toFloat() * r))
            }
        }

        val droplet = Path().apply {
            moveTo(cx, cy - 57f * scale)
            cubicTo(cx + 10f * scale, cy - 63f * scale, cx + 31f * scale, cy - 72f * scale, cx + 34f * scale, cy - 59f * scale)
            cubicTo(cx + 13f * scale, cy - 48f * scale, cx + 22f * scale, cy - 32f * scale, cx + 35f * scale, cy - 15f * scale)
            cubicTo(cx + 56f * scale, cy + 14f * scale, cx + 46f * scale, cy + 50f * scale, cx + 15f * scale, cy + 59f * scale)
            cubicTo(cx - 17f * scale, cy + 69f * scale, cx - 51f * scale, cy + 45f * scale, cx - 49f * scale, cy + 10f * scale)
            cubicTo(cx - 48f * scale, cy - 17f * scale, cx - 28f * scale, cy - 39f * scale, cx, cy - 57f * scale)
            close()
        }
        drawPath(droplet, Brush.linearGradient(listOf(Color(0xFF65E6D1), Color(0xFF21A9A7), Color(0xFF087E8B)), Offset(cx - 35f * scale, cy - 60f * scale), Offset(cx + 38f * scale, cy + 62f * scale)))
        drawPath(droplet, Color(0x668DF8EA), style = Stroke(2f * scale))

        // Expression is selected from live voice-delivery analysis.
        val eyeY = cy - 2f * scale
        val eyeColor = Color(0xFFF4FFFC)
        val browColor = Color(0xFF063B43)
        val leftEye = p(-17f, -2f)
        val rightEye = p(17f, -2f)
        val blink = mood == SeaflowMood.SLEEPY
        if (blink) {
            drawLine(eyeColor, p(-24f, -4f), p(-10f, -4f), 2.5f * scale, StrokeCap.Round)
            drawLine(eyeColor, p(10f, -4f), p(24f, -4f), 2.5f * scale, StrokeCap.Round)
        } else {
            drawOval(eyeColor, topLeft = Offset(leftEye.x - 4.5f * scale, eyeY - 7f * scale), size = Size(9f * scale, 16f * scale))
            drawOval(eyeColor, topLeft = Offset(rightEye.x - 4.5f * scale, eyeY - 7f * scale), size = Size(9f * scale, 16f * scale))
        }

        when (mood) {
            SeaflowMood.FRUSTRATED -> {
                drawLine(browColor, p(-25f,-16f), p(-10f,-12f), 2.6f*scale, StrokeCap.Round)
                drawLine(browColor, p(10f,-12f), p(25f,-16f), 2.6f*scale, StrokeCap.Round)
            }
            SeaflowMood.GENTLE, SeaflowMood.SLEEPY -> {
                drawLine(browColor, p(-24f,-13f), p(-11f,-15f), 2f*scale, StrokeCap.Round)
                drawLine(browColor, p(11f,-15f), p(24f,-13f), 2f*scale, StrokeCap.Round)
            }
            else -> {
                drawLine(browColor, p(-25f,-16f), p(-10f,-13f), 2.6f*scale, StrokeCap.Round)
                drawLine(browColor, p(10f,-13f), p(25f,-16f), 2.6f*scale, StrokeCap.Round)
            }
        }

        val mouth = Path().apply {
            when (mood) {
                SeaflowMood.GENTLE, SeaflowMood.SLEEPY -> {
                    moveTo(p(-12f, 21f).x, p(-12f, 21f).y)
                    quadraticTo(p(0f, 27f).x, p(0f, 27f).y, p(12f, 21f).x, p(12f, 21f).y)
                }
                SeaflowMood.FRUSTRATED -> {
                    moveTo(p(-12f, 27f).x, p(-12f, 27f).y)
                    quadraticTo(p(0f, 15f).x, p(0f, 15f).y, p(12f, 27f).x, p(12f, 27f).y)
                }
                else -> {
                    moveTo(p(-13f, 19f).x, p(-13f, 19f).y)
                    quadraticTo(p(0f, 34f + mouthOpen * 5f).x, p(0f, 34f + mouthOpen * 5f).y, p(13f, 19f).x, p(13f, 19f).y)
                }
            }
        }
        drawPath(mouth, Color(0xFF063B43), style = Stroke(width = (if (speaking) 3.8f else 3f) * scale, cap = StrokeCap.Round))

        // Waterline detail at the base echoes the supplied droplet artwork.
        val wave = Path().apply {
            moveTo(p(-39f, 37f).x, p(-39f, 37f).y)
            cubicTo(p(-20f, 48f).x, p(-20f, 48f).y, p(-7f, 32f).x, p(-7f, 32f).y, p(8f, 39f).x, p(8f, 39f).y)
            cubicTo(p(22f, 46f).x, p(22f, 46f).y, p(32f, 37f).x, p(32f, 37f).y, p(42f, 38f).x, p(42f, 38f).y)
        }
        drawPath(wave, Color(0x668DFFF0), style = Stroke(1.5f * scale, cap = StrokeCap.Round))
    }
}
