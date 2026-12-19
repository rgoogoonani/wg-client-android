package io.github.rgoogoonani.wgclient.ui.glass

import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.emptyBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.shadow.Shadow
import io.github.rgoogoonani.wgclient.ui.theme.LocalGlass
import kotlin.math.cos
import kotlin.math.sin

/** The layer glass surfaces refract: the aurora background. */
val LocalBackdrop = staticCompositionLocalOf<Backdrop> { emptyBackdrop() }

private val hasBlur = Build.VERSION.SDK_INT >= 31

/**
 * Aurora blobs, recorded into [backdrop] for the glass.
 *
 * The blobs drift only while [moving] (connecting). A still background matters:
 * every glass surface re-blurs whatever is behind it each time the background
 * changes, so a never-ending animation kept the GPU busy on every frame.
 */
@Composable
fun AuroraBackground(backdrop: LayerBackdrop, modifier: Modifier = Modifier, energy: Float = 0f, moving: Boolean = false) {
    val glass = LocalGlass.current
    val phaseAnim = remember { Animatable(0f) }
    LaunchedEffect(moving) {
        if (moving) {
            while (true) {
                phaseAnim.animateTo(phaseAnim.value + (2 * Math.PI).toFloat(), tween(26_000, easing = LinearEasing))
            }
        }
    }
    Canvas(modifier.fillMaxSize().layerBackdrop(backdrop)) {
        val phase = phaseAnim.value
        drawRect(glass.base)
        val w = size.width
        val h = size.height
        val r = maxOf(w, h) * (0.48f + 0.08f * energy)
        // Dark mode keeps the night sky dark so white text stays readable.
        val strength = if (glass.dark) 0.30f + 0.14f * energy else 0.55f + 0.25f * energy
        glass.aurora.forEachIndexed { i, c ->
            val a = phase + i * 2.1f
            val center = Offset(
                w * (0.5f + 0.32f * cos(a + i)),
                h * (0.28f + 0.22f * i + 0.12f * sin(a * 1.3f)),
            )
            drawCircle(
                Brush.radialGradient(listOf(c.copy(alpha = c.alpha * strength), Color.Transparent), center, r),
                radius = r, center = center,
            )
        }
    }
}

/** A liquid-glass panel. */
@Composable
fun GlassSurface(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(28.dp),
    tint: Color? = null,
    refraction: Dp = 16.dp,
    onClick: (() -> Unit)? = null,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    content: @Composable BoxScope.() -> Unit,
) {
    val glass = LocalGlass.current
    val backdrop = LocalBackdrop.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.97f else 1f, label = "press")
    val surface = tint ?: glass.surfaceTint
    val fallback = if (glass.dark) Color.White.copy(alpha = 0.10f) else Color.White.copy(alpha = 0.62f)
    Box(
        modifier
            .scale(scale)
            .drawBackdrop(
                backdrop = backdrop,
                shape = { shape },
                effects = {
                    vibrancy()
                    blur(20.dp.toPx())
                    lens(refraction.toPx(), refraction.toPx() * 2f)
                },
                highlight = { Highlight.Default },
                shadow = { Shadow(radius = 24.dp, color = Color.Black.copy(alpha = if (glass.dark) 0.30f else 0.10f)) },
                onDrawSurface = { drawRect(if (hasBlur) surface else fallback) },
            )
            .clip(shape)
            .border(0.7.dp, Brush.linearGradient(listOf(glass.stroke, glass.stroke.copy(alpha = 0.05f))), shape)
            .then(
                if (onClick != null) Modifier.clickable(interaction, indication = null, role = Role.Button, onClick = onClick)
                else Modifier
            )
            .padding(contentPadding),
        content = content,
    )
}

/**
 * Light glass for items repeated in lists (configs, apps, test results, usage
 * rows): a translucent fill with a soft sheen and edge, without sampling the
 * backdrop. Real glass blurs what is behind it on every frame it moves, which is
 * fine for a few panels but made long lists stutter.
 */
@Composable
fun GlassTile(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(24.dp),
    tint: Color? = null,
    onClick: (() -> Unit)? = null,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    content: @Composable BoxScope.() -> Unit,
) {
    val glass = LocalGlass.current
    val fill = tint ?: glass.surfaceTint
    val sheen = Color.White.copy(alpha = if (glass.dark) 0.06f else 0.20f)
    Box(
        modifier
            .clip(shape)
            .background(fill)
            .background(Brush.verticalGradient(listOf(sheen, Color.Transparent)))
            .border(0.7.dp, Brush.linearGradient(listOf(glass.stroke, glass.stroke.copy(alpha = 0.05f))), shape)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(contentPadding),
        content = content,
    )
}

/** Pill-shaped glass button. */
@Composable
fun GlassButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accent: Color? = null,
    enabled: Boolean = true,
    leading: (@Composable () -> Unit)? = null,
) {
    val glass = LocalGlass.current
    GlassSurface(
        modifier = modifier.height(52.dp),
        shape = RoundedCornerShape(26.dp),
        tint = accent?.copy(alpha = if (enabled) 0.42f else 0.15f) ?: glass.surfaceTint,
        onClick = if (enabled) onClick else null,
        contentPadding = PaddingValues(horizontal = 20.dp),
    ) {
        Row(Modifier.align(Alignment.Center), verticalAlignment = Alignment.CenterVertically) {
            if (leading != null) {
                leading()
                Box(Modifier.padding(end = 8.dp))
            }
            Text(
                text,
                color = if (enabled) glass.text else glass.textDim,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** Two or more glass segments, the selected one lit. */
@Composable
fun GlassSegmented(
    options: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    accent: Color = io.github.rgoogoonani.wgclient.ui.theme.Brand.Green,
) {
    val glass = LocalGlass.current
    GlassSurface(modifier.fillMaxWidth().height(48.dp), shape = RoundedCornerShape(24.dp), contentPadding = PaddingValues(4.dp)) {
        Row(Modifier.fillMaxSize()) {
            options.forEachIndexed { i, label ->
                val on = i == selected
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxSize()
                        .clip(RoundedCornerShape(20.dp))
                        .then(
                            if (on) Modifier.background(accent.copy(alpha = 0.35f)).border(0.7.dp, glass.stroke, RoundedCornerShape(20.dp))
                            else Modifier
                        )
                        .clickable(role = Role.Tab) { onSelect(i) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(label, color = if (on) glass.text else glass.textDim, fontWeight = if (on) FontWeight.Bold else FontWeight.Medium)
                }
            }
        }
    }
}

/** Small colored pill (grade, ping, protocol). */
@Composable
fun Pill(text: String, color: Color, modifier: Modifier = Modifier) {
    Box(
        modifier
            .clip(CircleShape)
            .background(color.copy(alpha = 0.16f))
            .border(0.7.dp, color.copy(alpha = 0.6f), CircleShape)
            .padding(horizontal = 10.dp, vertical = 3.dp)
    ) {
        Text(text, color = color, style = androidx.compose.material3.MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun GlassRow(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) =
    Row(modifier, verticalAlignment = Alignment.CenterVertically, content = content)
