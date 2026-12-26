package tutor

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import tutor.platform.platformName

internal fun welcome(platform: String): String =
    if (platform.isBlank()) "Ready" else "Ready on $platform"

@Composable
fun App() {
    val message = remember { welcome(platformName()) }
    Column(
        modifier = Modifier.fillMaxSize().background(Color(0xFFF7F9FF))
            .safeDrawingPadding().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
    ) {
        BasicText("English Speaking", style = TextStyle(
            color = Color(0xFF13284A), fontSize = 30.sp, fontWeight = FontWeight.Bold,
        ))
        BasicText(message, style = TextStyle(color = Color(0xFF145B53), fontSize = 18.sp))
    }
}
