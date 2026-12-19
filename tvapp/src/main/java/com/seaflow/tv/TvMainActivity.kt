package com.seaflow.tv

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

class TvMainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { TvCompanionHome() }
    }
}

@Composable
private fun TvCompanionHome() {
    MaterialTheme(colorScheme = darkColorScheme(
        primary = Color(0xFF25C7E8),
        background = Color(0xFF071426),
        surface = Color(0xFF10243D)
    )) {
        Surface(Modifier.fillMaxSize(), color = Color(0xFF071426)) {
            Column(
                Modifier.fillMaxSize().padding(48.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text("SEA FLOW", style = MaterialTheme.typography.displayMedium, color = Color.White)
                Text("TV COMPANION", style = MaterialTheme.typography.titleLarge, color = Color(0xFF25C7E8))
                Text(
                    "This is the TV-side application. Install the SEA FLOW Phone app on your phone and the SEA FLOW TV app on this television.",
                    style = MaterialTheme.typography.bodyLarge,
                    color = Color(0xFFB7C7D8),
                    modifier = Modifier.padding(top = 24.dp, bottom = 20.dp)
                )
                Text(
                    "Pairing service is not enabled in this build yet.",
                    style = MaterialTheme.typography.titleMedium,
                    color = Color(0xFFFFC36B)
                )
            }
        }
    }
}