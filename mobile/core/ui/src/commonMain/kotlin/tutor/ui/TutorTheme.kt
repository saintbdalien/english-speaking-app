package tutor.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object Space {
    val small = 8.dp
    val medium = 16.dp
    val large = 24.dp
    val section = 32.dp
}

private val light = lightColorScheme(
    background = Color(0xFFFFFCF5),
    onBackground = Color(0xFF1E243D),
    primary = Color(0xFF5238C7),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE9E3FF),
    onPrimaryContainer = Color(0xFF2D2162),
    surfaceVariant = Color(0xFFF2EFE9),
    onSurfaceVariant = Color(0xFF535669),
)

private val dark = darkColorScheme(
    background = Color(0xFF050B0E),
    onBackground = Color(0xFFF4FFF3),
    primary = Color(0xFFB4FF6A),
    onPrimary = Color(0xFF102012),
    primaryContainer = Color(0xFF193329),
    onPrimaryContainer = Color(0xFFE4FFD0),
    surface = Color(0xFF101A1D),
    onSurface = Color(0xFFF4FFF3),
    surfaceVariant = Color(0xFF17272A),
    onSurfaceVariant = Color(0xFFA8BDB8),
)

@Composable
fun TutorTheme(darkMode: Boolean = true, content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (darkMode) dark else light, content = content)
}

@Composable
fun PageHeading(title: String) {
    Text(
        title,
        modifier = Modifier.semantics { heading() },
        style = MaterialTheme.typography.headlineLarge,
        fontWeight = FontWeight.Bold,
        fontSize = 36.sp,
        lineHeight = 42.sp,
        letterSpacing = (-1).sp,
    )
}

@Composable
fun SupportingText(text: String) {
    Text(
        text,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyLarge,
    )
}

@Composable
fun PrimaryAction(label: String, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
        shape = RoundedCornerShape(18.dp),
    ) {
        Text(label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
    }
}
