package io.github.romankern89.zaprett.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

// Brand: the teal → blue gradient of the zaprett mark (same as the Windows app and the router).
val BrandTeal = Color(0xFF0E7C86)
val BrandBlue = Color(0xFF1B4DB8)

/** Colours for the bypass states, kept apart from the Material roles so they read the same in both themes. */
@Immutable
data class StatusColors(val on: Color, val onContainer: Color, val off: Color, val warn: Color, val error: Color)

val LocalStatusColors = staticCompositionLocalOf {
    StatusColors(Color(0xFF16A34A), Color(0xFFDCFCE7), Color(0xFF64748B), Color(0xFFD97706), Color(0xFFDC2626))
}

private val Light = lightColorScheme(
    primary = BrandTeal,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFCDEFF1),
    onPrimaryContainer = Color(0xFF00363B),
    secondary = BrandBlue,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFDCE4FB),
    onSecondaryContainer = Color(0xFF0B1E4D),
    tertiary = Color(0xFF16A34A),
    background = Color(0xFFF6F8FB),
    onBackground = Color(0xFF0F172A),
    surface = Color(0xFFF6F8FB),
    onSurface = Color(0xFF0F172A),
    surfaceVariant = Color(0xFFE2E8F0),
    onSurfaceVariant = Color(0xFF475569),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFFFFFFF),
    surfaceContainer = Color(0xFFEEF2F7),
    surfaceContainerHigh = Color(0xFFE7ECF3),
    outline = Color(0xFF94A3B8),
    outlineVariant = Color(0xFFCBD5E1),
    error = Color(0xFFDC2626),
)

private val Dark = darkColorScheme(
    primary = Color(0xFF5CC8D1),
    onPrimary = Color(0xFF00363B),
    primaryContainer = Color(0xFF0A4F56),
    onPrimaryContainer = Color(0xFFCDEFF1),
    secondary = Color(0xFF9DB6FF),
    onSecondary = Color(0xFF0B1E4D),
    secondaryContainer = Color(0xFF1E3A8A),
    onSecondaryContainer = Color(0xFFDCE4FB),
    tertiary = Color(0xFF4ADE80),
    background = Color(0xFF0B1220),
    onBackground = Color(0xFFE2E8F0),
    surface = Color(0xFF0B1220),
    onSurface = Color(0xFFE2E8F0),
    surfaceVariant = Color(0xFF1E293B),
    onSurfaceVariant = Color(0xFF94A3B8),
    surfaceContainerLowest = Color(0xFF070D18),
    surfaceContainerLow = Color(0xFF111A2B),
    surfaceContainer = Color(0xFF152033),
    surfaceContainerHigh = Color(0xFF1B2740),
    outline = Color(0xFF475569),
    outlineVariant = Color(0xFF263449),
    error = Color(0xFFF87171),
)

private val AppTypography = Typography().let { t ->
    t.copy(
        headlineMedium = t.headlineMedium.copy(fontWeight = FontWeight.SemiBold),
        titleLarge = t.titleLarge.copy(fontWeight = FontWeight.SemiBold),
        titleMedium = t.titleMedium.copy(fontWeight = FontWeight.SemiBold),
        bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 24.sp),
        bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
    )
}

@Composable
fun ZaprettTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (dark) Dark else Light, typography = AppTypography, content = content)
}
