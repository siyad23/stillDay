package dev.stillday.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.stillday.ui.resources.Res
import dev.stillday.ui.resources.inter_variable
import org.jetbrains.compose.resources.Font
import dev.stillday.domain.ThemeChoice

fun stilldayColorScheme(theme: ThemeChoice, systemDark: Boolean): ColorScheme = when (theme) {
    ThemeChoice.AMOLED -> darkColorScheme(primary = Color(0xFFCDEDAC), onPrimary = Color(0xFF14240D),
        background = Color.Black, surface = Color.Black, surfaceContainerLowest = Color.Black,
        surfaceContainerLow = Color(0xFF0D0D10), surfaceContainer = Color(0xFF151519),
        surfaceContainerHigh = Color(0xFF1C1C21), surfaceContainerHighest = Color(0xFF25252B),
        surfaceBright = Color(0xFF29292E), surfaceDim = Color.Black,
        surfaceVariant = Color(0xFF222227), onSurface = Color(0xFFF5F4F0),
        onSurfaceVariant = Color(0xFFB8B7C0), outlineVariant = Color(0xFF33333A),
        error = Color(0xFFFFB0A5), onError = Color(0xFF451512))
    ThemeChoice.CHARCOAL -> darkColorScheme(primary = Color(0xFF9AD2AE), onPrimary = Color(0xFF183824),
        background = Color(0xFF151917), surface = Color(0xFF151917), surfaceContainer = Color(0xFF202622),
        surfaceVariant = Color(0xFF303A33), onSurface = Color(0xFFE3E9E2), onSurfaceVariant = Color(0xFFB6C1B7), outlineVariant = Color(0xFF364038))
    ThemeChoice.MIDNIGHT -> darkColorScheme(primary = Color(0xFFAECBF3), onPrimary = Color(0xFF1F344C),
        background = Color(0xFF12171E), surface = Color(0xFF12171E), surfaceContainer = Color(0xFF1D2530),
        surfaceVariant = Color(0xFF2C3745), onSurface = Color(0xFFE2E7EF), onSurfaceVariant = Color(0xFFB7C1CE), outlineVariant = Color(0xFF354150))
    ThemeChoice.SAND -> lightColorScheme(primary = Color(0xFF80551A), onPrimary = Color.White,
        background = Color(0xFFF7F3EB), surface = Color(0xFFF7F3EB), surfaceContainer = Color(0xFFEEEBE2),
        surfaceVariant = Color(0xFFE7E2D5), onSurface = Color(0xFF302F29), onSurfaceVariant = Color(0xFF6B685D), outlineVariant = Color(0xFFDBD6C9))
    ThemeChoice.PAPER -> lightColorScheme(primary = Color(0xFF316349), onPrimary = Color.White,
        background = Color(0xFFF8F9F5), surface = Color(0xFFF8F9F5), surfaceContainer = Color(0xFFEEF1E9),
        surfaceVariant = Color(0xFFE2E9DF), onSurface = Color(0xFF242C26), onSurfaceVariant = Color(0xFF626F65), outlineVariant = Color(0xFFD7DFD4))
    ThemeChoice.SYSTEM -> stilldayColorScheme(if (systemDark) ThemeChoice.CHARCOAL else ThemeChoice.PAPER, systemDark)
}

val TileClass = Color(0xFFFF9477)
val TileMeal = Color(0xFFADB9FF)
val TileExam = Color(0xFFF1CF94)
val ActiveLime = Color(0xFFCDEDAC)
val TileInk = Color(0xFF181517)

@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
@Composable private fun interFamily(): FontFamily {
    val fonts = listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold).map { weight ->
        Font(Res.font.inter_variable, weight = weight, variationSettings = FontVariation.Settings(FontVariation.weight(weight.weight)))
    }
    return remember(fonts) { FontFamily(fonts) }
}

private fun stilldayTypography(Inter: FontFamily) = Typography(
    displayLarge = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Bold, fontSize = 54.sp, lineHeight = 58.sp),
    displayMedium = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Bold, fontSize = 40.sp, lineHeight = 46.sp),
    displaySmall = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Bold, fontSize = 34.sp, lineHeight = 39.sp),
    headlineLarge = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Bold, fontSize = 30.sp, lineHeight = 36.sp),
    headlineMedium = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Bold, fontSize = 26.sp, lineHeight = 32.sp),
    headlineSmall = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Bold, fontSize = 22.sp, lineHeight = 28.sp),
    titleLarge = TextStyle(fontFamily = Inter, fontWeight = FontWeight.SemiBold, fontSize = 20.sp, lineHeight = 26.sp),
    titleMedium = TextStyle(fontFamily = Inter, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 22.sp),
    titleSmall = TextStyle(fontFamily = Inter, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 19.sp),
    bodyLarge = TextStyle(fontFamily = Inter, fontSize = 16.sp, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontFamily = Inter, fontSize = 14.sp, lineHeight = 21.sp),
    bodySmall = TextStyle(fontFamily = Inter, fontSize = 12.sp, lineHeight = 17.sp),
    labelLarge = TextStyle(fontFamily = Inter, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, lineHeight = 18.sp),
    labelMedium = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 17.sp),
    labelSmall = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 15.sp)
)

@Composable fun StilldayTheme(choice: ThemeChoice, content: @Composable () -> Unit) {
    val base = stilldayColorScheme(choice, isSystemInDarkTheme())
    val colors = base.copy(secondary = base.primary, onSecondary = base.onPrimary,
        secondaryContainer = base.primary.copy(alpha = 0.20f).compositeOver(base.background), onSecondaryContainer = base.onSurface,
        tertiary = base.primary, onTertiary = base.onPrimary,
        tertiaryContainer = base.surfaceVariant, onTertiaryContainer = base.onSurface,
        outline = base.onSurfaceVariant.copy(alpha = 0.65f),
        inverseSurface = base.onSurface, inverseOnSurface = base.background, inversePrimary = base.primary)
    SystemBarsEffect(colors.background, colors.onSurface)
    val inter = interFamily()
    val typography = remember(inter) { stilldayTypography(inter) }
    MaterialTheme(colorScheme = colors, typography = typography, shapes = Shapes(
        extraSmall = RoundedCornerShape(10.dp), small = RoundedCornerShape(14.dp),
        medium = RoundedCornerShape(18.dp), large = RoundedCornerShape(22.dp),
        extraLarge = RoundedCornerShape(26.dp)
    ), content = content)
}

/**
 * Matches the platform's window chrome to the theme: the system bar icons on Android, the title bar on Windows.
 * [content] is the theme's text colour on [background].
 */
@Composable expect fun SystemBarsEffect(background: Color, content: Color)
