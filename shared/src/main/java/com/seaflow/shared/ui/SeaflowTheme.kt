package com.seaflow.shared.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.seaflow.shared.R

/**
 * Official SEA FLOW consumer-electronics design system.
 * Clean white architectural foundation with charcoal ink and disciplined
 * cyan-teal, signal coral, warm amber, and verified emerald accents.
 */
object SeaflowColors {
    val Background = Color(0xFFF6F8FA)
    val Surface = Color(0xFFFFFFFF)
    val SurfaceSubtle = Color(0xFFEDF1F5)
    val SurfaceDark = Color(0xFF141B24)
    val Border = Color(0xFFE1E7EF)
    val BorderStrong = Color(0xFFCBD5E1)

    val Charcoal = Color(0xFF111827)
    val Slate = Color(0xFF475569)
    val Muted = Color(0xFF64748B)
    val SubtleText = Color(0xFF94A3B8)

    val Teal = Color(0xFF0097B2)
    val TealSoft = Color(0xFFE3F4F8)
    val Coral = Color(0xFFE85D4A)
    val CoralSoft = Color(0xFFFDECE9)
    val Amber = Color(0xFFE07A16)
    val AmberSoft = Color(0xFFFEF3E6)
    val Emerald = Color(0xFF0F8A5F)
    val EmeraldSoft = Color(0xFFE6F6F0)

    // Semantic aliases
    val DeepNavy = Background
    val OceanSurface = Surface
    val ElevatedPanel = SurfaceSubtle
    val GlassSurface = Color(0xF5FFFFFF)
    val GlassBorder = Border
    val Cyan = Teal
    val Aqua = Teal
    val AquaSoft = Teal
    val WaveBlue = Charcoal
    val TextPrimary = Charcoal
    val TextMuted = Slate
    val TextDim = Muted
    val Success = Emerald
    val Warning = Amber
    val Error = Coral
}

val SeaflowLightColorScheme = lightColorScheme(
    primary = SeaflowColors.Charcoal,
    onPrimary = Color.White,
    secondary = SeaflowColors.Teal,
    onSecondary = Color.White,
    tertiary = SeaflowColors.Coral,
    onTertiary = Color.White,
    background = SeaflowColors.Background,
    onBackground = SeaflowColors.Charcoal,
    surface = SeaflowColors.Surface,
    onSurface = SeaflowColors.Charcoal,
    surfaceVariant = SeaflowColors.SurfaceSubtle,
    onSurfaceVariant = SeaflowColors.Slate,
    outline = SeaflowColors.Border,
    error = SeaflowColors.Coral,
    onError = Color.White
)

@Composable
fun SeaflowTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = SeaflowLightColorScheme,
        content = content
    )
}

/** Official corporate SEA FLOW symbol + wordmark lockup for light or dark surfaces. */
@Composable
fun SeaflowWordmark(
    modifier: Modifier = Modifier,
    darkSurface: Boolean = false,
    markSize: Dp = 32.dp,
    fontSizeSp: Float = 19f,
    suffix: String? = null
) {
    val markRes = if (darkSurface) R.drawable.ic_seaflow_logo else R.drawable.ic_seaflow_mark_light
    val primaryText = if (darkSurface) Color.White else SeaflowColors.Charcoal
    val accentText = if (darkSurface) Color(0xFF39C5DE) else SeaflowColors.Teal

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Image(
            painter = painterResource(markRes),
            contentDescription = "SEA FLOW logo",
            modifier = Modifier.size(markSize)
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "SEA",
                color = primaryText,
                fontSize = fontSizeSp.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = 1.4.sp
            )
            Text(
                text = "FLOW",
                color = accentText,
                fontSize = fontSizeSp.sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 1.4.sp
            )
            if (!suffix.isNullOrBlank()) {
                Text(
                    text = "  $suffix",
                    color = SeaflowColors.Muted,
                    fontSize = (fontSizeSp * 0.72f).sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 1.6.sp
                )
            }
        }
    }
}

@Composable
fun StgFooter(modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.fillMaxWidth().padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "SEA FLOW  ·  ",
            color = SeaflowColors.SubtleText,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold
        )
        Text(
            text = "Shiva Technologies Group",
            color = SeaflowColors.Muted,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium
        )
    }
}
