package io.github.rgoogoonani.wgclient.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import io.github.rgoogoonani.wgclient.R
import io.github.rgoogoonani.wgclient.core.quality.Band
import io.github.rgoogoonani.wgclient.data.ThemeMode

/** Brand palette shared with the Windows client. */
object Brand {
    val Base = Color(0xFF0B1020)
    val Violet = Color(0xFF7C5CFF)
    val Cyan = Color(0xFF22D3EE)
    val Pink = Color(0xFFF472B6)
    val Connected = Color(0xFF34D399)
    val Connecting = Color(0xFFFBBF24)
    val Error = Color(0xFFF87171)
    val Idle = Color(0xFF94A3B8)

    fun band(b: Band): Color = Color(b.argb)
}

@Immutable
data class GlassColors(
    val dark: Boolean,
    val base: Color,
    val surfaceTint: Color,
    val stroke: Color,
    val text: Color,
    val textDim: Color,
    val aurora: List<Color>,
)

val LocalGlass = staticCompositionLocalOf {
    GlassColors(true, Brand.Base, Color.White.copy(0.08f), Color.White.copy(0.16f), Color.White, Color.White.copy(0.65f), listOf())
}

private fun vazir(weight: Int) = Font(
    R.font.vazirmatn,
    weight = FontWeight(weight),
    variationSettings = FontVariation.Settings(FontVariation.weight(weight)),
)

val Vazirmatn = FontFamily(vazir(300), vazir(400), vazir(500), vazir(600), vazir(700), vazir(800))

/**
 * In Persian every paragraph is right-to-left, even when it starts with a
 * Latin word ("WireGuard · ۴ گیگابایت"); Compose would otherwise guess from
 * the first letter and flip the line.
 */
private fun typography(rtl: Boolean): Typography {
    val base = Typography()
    val dir = if (rtl) TextDirection.Rtl else TextDirection.Ltr
    fun TextStyle.v() = copy(fontFamily = Vazirmatn, textDirection = dir)
    return Typography(
        displayLarge = base.displayLarge.v(), displayMedium = base.displayMedium.v(), displaySmall = base.displaySmall.v(),
        headlineLarge = base.headlineLarge.v(), headlineMedium = base.headlineMedium.v(),
        headlineSmall = base.headlineSmall.v().copy(fontWeight = FontWeight.Bold),
        titleLarge = base.titleLarge.v().copy(fontWeight = FontWeight.Bold), titleMedium = base.titleMedium.v().copy(fontWeight = FontWeight.SemiBold),
        titleSmall = base.titleSmall.v(), bodyLarge = base.bodyLarge.v(), bodyMedium = base.bodyMedium.v(),
        bodySmall = base.bodySmall.v(), labelLarge = base.labelLarge.v().copy(fontWeight = FontWeight.SemiBold),
        labelMedium = base.labelMedium.v(), labelSmall = base.labelSmall.v().copy(fontSize = 11.sp),
    )
}

@Composable
fun WgTheme(mode: ThemeMode, content: @Composable () -> Unit) {
    val dark = when (mode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
    }
    val glass = if (dark) GlassColors(
        dark = true,
        base = Brand.Base,
        surfaceTint = Color.White.copy(alpha = 0.07f),
        stroke = Color.White.copy(alpha = 0.18f),
        text = Color(0xFFF5F7FF),
        textDim = Color(0xFFF5F7FF).copy(alpha = 0.62f),
        aurora = listOf(Brand.Violet, Brand.Cyan, Brand.Pink),
    ) else GlassColors(
        dark = false,
        base = Color(0xFFEEF1FA),
        surfaceTint = Color.White.copy(alpha = 0.45f),
        stroke = Color.White.copy(alpha = 0.85f),
        text = Color(0xFF0F172A),
        textDim = Color(0xFF0F172A).copy(alpha = 0.6f),
        aurora = listOf(Brand.Violet.copy(alpha = 0.55f), Brand.Cyan.copy(alpha = 0.5f), Brand.Pink.copy(alpha = 0.45f)),
    )
    val scheme = if (dark) darkColorScheme(
        primary = Brand.Violet, secondary = Brand.Cyan, tertiary = Brand.Pink, background = Brand.Base,
        surface = Color(0xFF151B33), onSurface = glass.text, onBackground = glass.text, error = Brand.Error,
        surfaceContainerHigh = Color(0xFF1B2240), surfaceContainer = Color(0xFF151B33),
    ) else lightColorScheme(
        primary = Brand.Violet, secondary = Color(0xFF0891B2), tertiary = Color(0xFFDB2777), background = glass.base,
        surface = Color(0xFFF8FAFF), onSurface = glass.text, onBackground = glass.text, error = Color(0xFFDC2626),
    )
    CompositionLocalProvider(LocalGlass provides glass) {
        MaterialTheme(colorScheme = scheme, typography = typography(LocalLayoutDirection.current == LayoutDirection.Rtl), content = content)
    }
}
