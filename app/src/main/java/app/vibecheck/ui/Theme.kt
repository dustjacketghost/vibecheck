package app.vibecheck.ui

import androidx.compose.ui.graphics.Brush
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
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

/** The dark grays behind everything. Brand uses the brand kit's slate; the others keep the original plum-tinted grays. */
enum class Neutrals(
    val background: Color,
    val onBackground: Color,
    val variant: Color,
    val onVariant: Color,
    val lowest: Color,
    val low: Color,
    val container: Color,
    val high: Color,
    val outline: Color,
) {
    PLUM(Color(0xFF121017), Color(0xFFEDE7F6), Color(0xFF2A2533), Color(0xFFC9C1D6), Color(0xFF0E0C12), Color(0xFF1A1720), Color(0xFF1E1A25), Color(0xFF241F2C), Color(0xFF8F869C)),
    SLATE(Color(0xFF161C24), Color(0xFFEEF2F6), Color(0xFF2E3844), Color(0xFFBCC4CC), Color(0xFF11161C), Color(0xFF1C232D), Color(0xFF212934), Color(0xFF28313C), Color(0xFF7E8995)),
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
    val neutrals: Neutrals = Neutrals.PLUM,
) {
    BRAND("Brand", Color(0xFF2BD46E), Color(0xFF00391B), Color(0xFF4A1F8A), Color(0xFFEBDDFF), Color(0xFFA66BFF), Color(0xFF24084D), Neutrals.SLATE),
    VIOLET("Violet", Color(0xFFB79CFF), Color(0xFF22143F), Color(0xFF4B3591), Color(0xFFE9DDFF), Color(0xFFFF9E7A), Color(0xFF3A1406)),
    OCEAN("Ocean", Color(0xFF7CC4FF), Color(0xFF06243D), Color(0xFF1F4C78), Color(0xFFD6ECFF), Color(0xFFFFB86B), Color(0xFF3A2200)),
    MINT("Mint", Color(0xFF6FE3B4), Color(0xFF00301F), Color(0xFF1E5E46), Color(0xFFCFF8E6), Color(0xFFFF8FA3), Color(0xFF3F0614)),
    SUNSET("Sunset", Color(0xFFFFA56B), Color(0xFF3A1800), Color(0xFF7A3A12), Color(0xFFFFE1CC), Color(0xFFB79CFF), Color(0xFF22143F)),
    ROSE("Rose", Color(0xFFFF8FB8), Color(0xFF3D0720), Color(0xFF7D2A4E), Color(0xFFFFD9E6), Color(0xFF7CC4FF), Color(0xFF06243D)),
    LEMON("Lemon", Color(0xFFF2E05C), Color(0xFF2E2800), Color(0xFF5E5410), Color(0xFFFFF6BF), Color(0xFFFF8FA3), Color(0xFF3F0614));

    companion object {
        fun fromName(name: String?): Accent = entries.firstOrNull { it.name == name } ?: BRAND
    }
}

/** The current color choice, so parts of the app can draw its fade. */
val LocalAccent = staticCompositionLocalOf { Accent.BRAND }

/**
 * The accent's fade, used on Keep, the countdown, chips and start buttons.
 * Brand uses the logo's own green, teal and purple; the others fade from their main to their second color.
 */
val Accent.gradientColors: List<Color>
    get() = if (this == Accent.BRAND) listOf(Color(0xFF1EC460), Color(0xFF4B829C), Color(0xFF8A2EE5)) else listOf(primary, secondary)

val Accent.gradient: Brush get() = Brush.linearGradient(gradientColors)

/** Text and icon color on top of [gradient]. */
val Accent.onGradient: Color get() = if (this == Accent.BRAND) Color.White else onPrimary

private fun colorsFor(accent: Accent) = darkColorScheme(
    primary = accent.primary,
    onPrimary = accent.onPrimary,
    primaryContainer = accent.primaryContainer,
    onPrimaryContainer = accent.onPrimaryContainer,
    secondary = accent.secondary,
    onSecondary = accent.onSecondary,
    background = accent.neutrals.background,
    onBackground = accent.neutrals.onBackground,
    surface = accent.neutrals.background,
    onSurface = accent.neutrals.onBackground,
    surfaceVariant = accent.neutrals.variant,
    onSurfaceVariant = accent.neutrals.onVariant,
    surfaceContainerLowest = accent.neutrals.lowest,
    surfaceContainerLow = accent.neutrals.low,
    surfaceContainer = accent.neutrals.container,
    surfaceContainerHigh = accent.neutrals.high,
    surfaceContainerHighest = accent.neutrals.variant,
    outline = accent.neutrals.outline,
    // The short notes at the bottom of the screen, such as the one with Undo.
    inverseSurface = accent.neutrals.variant,
    inverseOnSurface = accent.neutrals.onBackground,
    inversePrimary = accent.primary,
)

@Composable
fun VibeTheme(accent: Accent = Accent.BRAND, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalAccent provides accent) {
        MaterialTheme(colorScheme = colorsFor(accent), typography = VibeType, content = content)
    }
}
