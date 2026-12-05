package com.mia.ai.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.mia.ai.data.settings.ThemeChoice

/** Extra colors used by Sofia's glowing dark design. */
@Immutable
data class MiaPalette(
    val background: Color,
    val backgroundTop: Color,
    val surface: Color,
    val surfaceHigh: Color,
    val accent: Color,
    val accentSoft: Color,
    val glow: Color,
    val userBubbleStart: Color,
    val userBubbleEnd: Color,
    val miaBubble: Color,
    val online: Color = Color(0xFF4ADE80),
    val offline: Color = Color(0xFFF87171),
    val textPrimary: Color = Color(0xFFF5EEFF),
    val textSecondary: Color = Color(0xFFB9A8D6),
) {
    val backgroundBrush: Brush get() = Brush.verticalGradient(listOf(backgroundTop, background))
    val accentBrush: Brush get() = Brush.horizontalGradient(listOf(userBubbleStart, userBubbleEnd))
}

fun paletteFor(choice: ThemeChoice): MiaPalette = when (choice) {
    ThemeChoice.PURPLE_NIGHT -> MiaPalette(
        background = Color(0xFF0B0712), backgroundTop = Color(0xFF241238), surface = Color(0xFF1A1128),
        surfaceHigh = Color(0xFF261A3A), accent = Color(0xFFFF4FA0), accentSoft = Color(0xFFFF8CC6),
        glow = Color(0xFF9B4DFF), userBubbleStart = Color(0xFFFF4FA0), userBubbleEnd = Color(0xFFB04DFF),
        miaBubble = Color(0xFF231636),
    )
    ThemeChoice.PINK_NEON -> MiaPalette(
        background = Color(0xFF0E060C), backgroundTop = Color(0xFF3A0E2E), surface = Color(0xFF1E0D1A),
        surfaceHigh = Color(0xFF2E1428), accent = Color(0xFFFF3D8B), accentSoft = Color(0xFFFF9CC5),
        glow = Color(0xFFFF3D8B), userBubbleStart = Color(0xFFFF3D8B), userBubbleEnd = Color(0xFFFF7A59),
        miaBubble = Color(0xFF2A1224),
    )
    ThemeChoice.MIDNIGHT -> MiaPalette(
        background = Color(0xFF060814), backgroundTop = Color(0xFF151C44), surface = Color(0xFF10142B),
        surfaceHigh = Color(0xFF1A2042), accent = Color(0xFFE86BFF), accentSoft = Color(0xFFB9A2FF),
        glow = Color(0xFF5B6BFF), userBubbleStart = Color(0xFF8A5CFF), userBubbleEnd = Color(0xFFE86BFF),
        miaBubble = Color(0xFF181E3D),
    )
    ThemeChoice.AMOLED -> MiaPalette(
        background = Color(0xFF000000), backgroundTop = Color(0xFF0D0614), surface = Color(0xFF0E0A14),
        surfaceHigh = Color(0xFF1A1324), accent = Color(0xFFFF4FA0), accentSoft = Color(0xFFFF8CC6),
        glow = Color(0xFF7A3DCC), userBubbleStart = Color(0xFFFF4FA0), userBubbleEnd = Color(0xFF9B4DFF),
        miaBubble = Color(0xFF16101F),
    )
}

val LocalMiaPalette = staticCompositionLocalOf { paletteFor(ThemeChoice.PURPLE_NIGHT) }

private val MiaTypography = Typography(
    headlineLarge = TextStyle(fontWeight = FontWeight.Bold, fontSize = 34.sp, letterSpacing = 0.5.sp),
    headlineMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 26.sp),
    titleLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 20.sp),
    titleMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 16.sp),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 22.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
    labelLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 15.sp),
)

@Composable
fun MiaTheme(choice: ThemeChoice, content: @Composable () -> Unit) {
    val p = paletteFor(choice)
    val scheme = darkColorScheme(
        primary = p.accent,
        onPrimary = Color.White,
        primaryContainer = p.surfaceHigh,
        onPrimaryContainer = p.textPrimary,
        secondary = p.glow,
        onSecondary = Color.White,
        secondaryContainer = p.surfaceHigh,
        onSecondaryContainer = p.textPrimary,
        tertiary = p.accentSoft,
        background = p.background,
        onBackground = p.textPrimary,
        surface = p.surface,
        onSurface = p.textPrimary,
        surfaceVariant = p.surfaceHigh,
        onSurfaceVariant = p.textSecondary,
        surfaceContainer = p.surface,
        surfaceContainerHigh = p.surfaceHigh,
        surfaceContainerHighest = p.surfaceHigh,
        surfaceContainerLow = p.surface,
        outline = p.textSecondary.copy(alpha = 0.5f),
        outlineVariant = p.surfaceHigh,
        error = Color(0xFFFF6B81),
    )
    CompositionLocalProvider(LocalMiaPalette provides p) {
        MaterialTheme(colorScheme = scheme, typography = MiaTypography, content = content)
    }
}
