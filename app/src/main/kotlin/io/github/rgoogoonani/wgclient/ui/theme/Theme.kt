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

/** Brand palette shared with the Windows client: Green Ping greens on a near-black green base. */
object Brand {
    val Base = Color(0xFF06120C)
    val Green = Color(0xFF22C55E)
    val Teal = Color(0xFF2DD4BF)
    val Lime = Color(0xFFA3E635)
    val Connected = Color(0xFF34D399)
    val Connecting = Color(0xFFFBBF24)
    val Error = Color(0xFFF87171)
    val Idle = Color(0xFF8FA89A)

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
    /** Usage chart download / upload: green and sky blue stay apart for color-blind eyes (same as Windows). */
    val rx: Color = Color(0xFF16A34A),
    val tx: Color = Color(0xFF0EA5E9),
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
fun isDark(mode: ThemeMode): Boolean = when (mode) {
    ThemeMode.SYSTEM -> isSystemInDarkTheme()
    ThemeMode.DARK -> true
    ThemeMode.LIGHT -> false
}

@Composable
fun WgTheme(mode: ThemeMode, content: @Composable () -> Unit) {
    val dark = isDark(mode)
    val glass = if (dark) GlassColors(
        dark = true,
        base = Brand.Base,
        surfaceTint = Color.White.copy(alpha = 0.07f),
        stroke = Color.White.copy(alpha = 0.18f),
        text = Color(0xFFF2FBF5),
        textDim = Color(0xFFF2FBF5).copy(alpha = 0.62f),
        aurora = listOf(Brand.Green, Brand.Teal, Brand.Lime),
    ) else GlassColors(
        dark = false,
        base = Color(0xFFEEF7F1),
        surfaceTint = Color.White.copy(alpha = 0.45f),
        stroke = Color.White.copy(alpha = 0.85f),
        text = Color(0xFF0B1F14),
        textDim = Color(0xFF0B1F14).copy(alpha = 0.6f),
        aurora = listOf(Brand.Green.copy(alpha = 0.50f), Brand.Teal.copy(alpha = 0.45f), Brand.Lime.copy(alpha = 0.45f)),
        rx = Color(0xFF15803D),
        tx = Color(0xFF0369A1),
    )
    val scheme = if (dark) darkColorScheme(
        primary = Brand.Green, secondary = Brand.Teal, tertiary = Brand.Lime, background = Brand.Base,
        surface = Color(0xFF0E1F16), onSurface = glass.text, onBackground = glass.text, error = Brand.Error,
        surfaceContainerHigh = Color(0xFF13291D), surfaceContainer = Color(0xFF0E1F16),
    ) else lightColorScheme(
        primary = Color(0xFF16A34A), secondary = Color(0xFF0F766E), tertiary = Color(0xFF4D7C0F), background = glass.base,
        surface = Color(0xFFF7FCF8), onSurface = glass.text, onBackground = glass.text, error = Color(0xFFDC2626),
    )
    CompositionLocalProvider(LocalGlass provides glass) {
        MaterialTheme(colorScheme = scheme, typography = typography(LocalLayoutDirection.current == LayoutDirection.Rtl), content = content)
    }
}
