package app.vibecheck.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import app.vibecheck.R

/** Space Grotesk (SIL Open Font License, see assets/licenses) for headings and numbers. */
val SpaceGrotesk = FontFamily(
    Font(R.font.space_grotesk_medium, FontWeight.Medium),
    Font(R.font.space_grotesk_bold, FontWeight.Bold),
)

private fun TextStyle.grotesk() = copy(fontFamily = SpaceGrotesk)

private val VibeType = Typography().let { t ->
    t.copy(
        displayLarge = t.displayLarge.grotesk(),
        displayMedium = t.displayMedium.grotesk(),
        displaySmall = t.displaySmall.grotesk(),
        headlineLarge = t.headlineLarge.grotesk(),
        headlineMedium = t.headlineMedium.grotesk(),
        headlineSmall = t.headlineSmall.grotesk(),
        titleLarge = t.titleLarge.grotesk(),
    )
}

private val VibeColors = darkColorScheme(
    primary = Color(0xFFB79CFF),
    onPrimary = Color(0xFF22143F),
    primaryContainer = Color(0xFF4B3591),
    onPrimaryContainer = Color(0xFFE9DDFF),
    secondary = Color(0xFFFF9E7A),
    onSecondary = Color(0xFF3A1406),
    background = Color(0xFF121017),
    onBackground = Color(0xFFEDE7F6),
    surface = Color(0xFF121017),
    onSurface = Color(0xFFEDE7F6),
    surfaceVariant = Color(0xFF2A2533),
    onSurfaceVariant = Color(0xFFC9C1D6),
    surfaceContainerLowest = Color(0xFF0E0C12),
    surfaceContainerLow = Color(0xFF1A1720),
    surfaceContainer = Color(0xFF1E1A25),
    surfaceContainerHigh = Color(0xFF241F2C),
    surfaceContainerHighest = Color(0xFF2A2533),
    outline = Color(0xFF8F869C),
)

@Composable
fun VibeTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = VibeColors, typography = VibeType, content = content)
}
