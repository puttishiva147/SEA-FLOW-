package com.seaflow.shared.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** Official SEA FLOW ocean-glass design tokens. */
object SeaflowColors {
    val DeepNavy = Color(0xFF061120)
    val OceanSurface = Color(0xFF0D2038)
    val ElevatedPanel = Color(0xFF132C4A)
    val GlassSurface = Color(0xCC0D293E)
    val GlassBorder = Color(0x6649DCCB)
    val Cyan = Color(0xFF25C7E8)
    val Aqua = Color(0xFF39DCCB)
    val AquaSoft = Color(0xFF8CECE1)
    val WaveBlue = Color(0xFF4D86FF)
    val TextPrimary = Color(0xFFF3F7FC)
    val TextMuted = Color(0xFF9FB2C8)
    val TextDim = Color(0xFF7187A0)
    val Success = Color(0xFF4BE3A6)
    val Warning = Color(0xFFFFC36B)
    val Error = Color(0xFFFF6B7D)
}

val SeaflowDarkColorScheme = darkColorScheme(
    primary = SeaflowColors.Cyan,
    onPrimary = SeaflowColors.DeepNavy,
    secondary = SeaflowColors.Aqua,
    onSecondary = SeaflowColors.DeepNavy,
    tertiary = SeaflowColors.WaveBlue,
    background = SeaflowColors.DeepNavy,
    onBackground = SeaflowColors.TextPrimary,
    surface = SeaflowColors.OceanSurface,
    onSurface = SeaflowColors.TextPrimary,
    surfaceVariant = SeaflowColors.ElevatedPanel,
    onSurfaceVariant = SeaflowColors.TextMuted,
    error = SeaflowColors.Error
)

@Composable
fun SeaflowTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = SeaflowDarkColorScheme,
        content = content
    )
}

@Composable
fun StgFooter(modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.fillMaxWidth().padding(top = 8.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "SEA FLOW  ·  Developed by ",
            color = SeaflowColors.TextDim,
            style = MaterialTheme.typography.labelSmall
        )
        Text(
            text = "Shiva Technologies Group (STG)",
            color = SeaflowColors.TextMuted,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium
        )
    }
}
