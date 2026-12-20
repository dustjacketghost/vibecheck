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

/** The color choices in Settings. Each sets the main color and the second color used for skips and likes. */
enum class Accent(
    val label: String,
    val primary: Color,
    val onPrimary: Color,
    val primaryContainer: Color,
    val onPrimaryContainer: Color,
    val secondary: Color,
    val onSecondary: Color,
) {
    VIOLET("Violet", Color(0xFFB79CFF), Color(0xFF22143F), Color(0xFF4B3591), Color(0xFFE9DDFF), Color(0xFFFF9E7A), Color(0xFF3A1406)),
    OCEAN("Ocean", Color(0xFF7CC4FF), Color(0xFF06243D), Color(0xFF1F4C78), Color(0xFFD6ECFF), Color(0xFFFFB86B), Color(0xFF3A2200)),
    MINT("Mint", Color(0xFF6FE3B4), Color(0xFF00301F), Color(0xFF1E5E46), Color(0xFFCFF8E6), Color(0xFFFF8FA3), Color(0xFF3F0614)),
    SUNSET("Sunset", Color(0xFFFFA56B), Color(0xFF3A1800), Color(0xFF7A3A12), Color(0xFFFFE1CC), Color(0xFFB79CFF), Color(0xFF22143F)),
    ROSE("Rose", Color(0xFFFF8FB8), Color(0xFF3D0720), Color(0xFF7D2A4E), Color(0xFFFFD9E6), Color(0xFF7CC4FF), Color(0xFF06243D)),
    LEMON("Lemon", Color(0xFFF2E05C), Color(0xFF2E2800), Color(0xFF5E5410), Color(0xFFFFF6BF), Color(0xFFFF8FA3), Color(0xFF3F0614));

    companion object {
        fun fromName(name: String?): Accent = entries.firstOrNull { it.name == name } ?: VIOLET
    }
}

private fun colorsFor(accent: Accent) = darkColorScheme(
    primary = accent.primary,
    onPrimary = accent.onPrimary,
    primaryContainer = accent.primaryContainer,
    onPrimaryContainer = accent.onPrimaryContainer,
    secondary = accent.secondary,
    onSecondary = accent.onSecondary,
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
fun VibeTheme(accent: Accent = Accent.VIOLET, content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = colorsFor(accent), typography = VibeType, content = content)
}
