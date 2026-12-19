package io.github.rgoogoonani.wgclient.ui.components

import androidx.compose.foundation.Canvas
import io.github.rgoogoonani.wgclient.R
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.rgoogoonani.wgclient.ui.glass.GlassSurface
import io.github.rgoogoonani.wgclient.ui.theme.Brand
import io.github.rgoogoonani.wgclient.ui.theme.LocalGlass

/** Space the floating bottom bar takes, so lists can scroll past it. */
val BottomBarSpace = 112.dp

@Composable
fun ScreenTitle(
    text: String,
    modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null,
    actions: @Composable () -> Unit = {},
) {
    Row(
        modifier.fillMaxWidth().statusBarsPadding().padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(10.dp))
        }
        Text(text, style = MaterialTheme.typography.headlineSmall, color = LocalGlass.current.text, modifier = Modifier.weight(1f))
        actions()
    }
}

/** The neon logo on its own black, so it looks the same on dark and light glass. */
@Composable
fun LogoBadge(size: Dp, modifier: Modifier = Modifier) {
    Box(
        modifier.size(size).clip(RoundedCornerShape(size * 0.28f)).background(Color.Black),
        contentAlignment = Alignment.Center,
    ) {
        Image(painterResource(R.drawable.logo), null, Modifier.fillMaxWidth(0.92f))
    }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = LocalGlass.current.textDim,
        fontWeight = FontWeight.Bold,
        modifier = modifier.padding(start = 24.dp, end = 24.dp, top = 18.dp, bottom = 8.dp),
    )
}

/** A rounded glass card with the standard inner padding. */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    tint: Color? = null,
    padding: PaddingValues = PaddingValues(16.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    GlassSurface(modifier.fillMaxWidth(), tint = tint, onClick = onClick, contentPadding = padding) {
        Column(Modifier.fillMaxWidth(), content = content)
    }
}

/** A settings row with a switch; the whole row toggles. */
@Composable
fun SwitchRow(title: String, hint: String?, checked: Boolean, onChange: (Boolean) -> Unit, enabled: Boolean = true) {
    val glass = LocalGlass.current
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .clickable(enabled = enabled, role = Role.Switch) { onChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = if (enabled) glass.text else glass.textDim, style = MaterialTheme.typography.bodyLarge)
            if (hint != null) Text(hint, color = glass.textDim, style = MaterialTheme.typography.bodySmall)
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedTrackColor = Brand.Violet,
                checkedThumbColor = Color.White,
                uncheckedTrackColor = glass.text.copy(alpha = 0.12f),
                uncheckedBorderColor = glass.stroke,
                uncheckedThumbColor = glass.textDim,
            ),
        )
    }
}

/** A settings row that opens something. */
@Composable
fun ClickRow(
    title: String,
    value: String? = null,
    icon: ImageVector? = null,
    tint: Color? = null,
    onClick: () -> Unit,
) {
    val glass = LocalGlass.current
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, tint = tint ?: glass.text, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(14.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, color = tint ?: glass.text, style = MaterialTheme.typography.bodyLarge)
            if (value != null) Text(value, color = glass.textDim, style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** Round icon button on glass. */
@Composable
fun GlassIconButton(icon: ImageVector, contentDescription: String?, onClick: () -> Unit, modifier: Modifier = Modifier, tint: Color? = null) {
    GlassSurface(modifier.size(44.dp), shape = CircleShape, onClick = onClick) {
        Icon(icon, contentDescription, tint = tint ?: LocalGlass.current.text, modifier = Modifier.align(Alignment.Center).size(22.dp))
    }
}

/** Thin rounded progress bar; [fraction] in 0..1. */
@Composable
fun Meter(fraction: Float, color: Color, modifier: Modifier = Modifier) {
    val glass = LocalGlass.current
    Box(modifier.fillMaxWidth().height(6.dp).clip(CircleShape).background(glass.text.copy(alpha = 0.10f))) {
        Box(
            Modifier
                .fillMaxWidth(fraction.coerceIn(0f, 1f))
                .height(6.dp)
                .clip(CircleShape)
                .background(Brush.horizontalGradient(listOf(color.copy(alpha = 0.7f), color)))
        )
    }
}

@Composable
fun Dot(color: Color, size: Int = 10) {
    Box(Modifier.size(size.dp).clip(CircleShape).background(color))
}

/** Label above a value, for compact number rows. */
@Composable
fun Metric(label: String, value: String, color: Color? = null, modifier: Modifier = Modifier) {
    val glass = LocalGlass.current
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, color = glass.textDim, style = MaterialTheme.typography.labelMedium)
        Text(value, color = color ?: glass.text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
    }
}

/**
 * Ping history: a smooth line, gaps for lost samples (drawn as red ticks).
 * Drawn left to right in LTR and right to left in RTL, newest at the end.
 */
@Composable
fun Sparkline(samples: List<Double?>, color: Color, modifier: Modifier = Modifier, capacity: Int = 60) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val glass = LocalGlass.current
    Canvas(modifier.fillMaxWidth().height(40.dp)) {
        val values = samples.filterNotNull()
        drawLine(glass.text.copy(alpha = 0.08f), Offset(0f, size.height - 1), Offset(size.width, size.height - 1), 1f)
        if (values.isEmpty()) return@Canvas
        val max = (values.max() * 1.15).coerceAtLeast(5.0)
        val step = size.width / (capacity - 1).coerceAtLeast(1)
        val offset = capacity - samples.size
        fun x(i: Int): Float {
            val pos = (offset + i) * step
            return if (rtl) size.width - pos else pos
        }
        fun y(v: Double) = (size.height - 3f) - ((v / max) * (size.height - 6f)).toFloat()
        val path = Path()
        var open = false
        samples.forEachIndexed { i, v ->
            if (v == null) {
                open = false
                drawLine(Color(0xFFF87171), Offset(x(i), size.height * 0.15f), Offset(x(i), size.height * 0.85f), 2f)
            } else if (!open) {
                path.moveTo(x(i), y(v)); open = true
            } else path.lineTo(x(i), y(v))
        }
        drawPath(path, color, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round))
        samples.lastOrNull()?.let { drawCircle(color, 3.dp.toPx(), Offset(x(samples.size - 1), y(it))) }
    }
}

/**
 * Stacked bar chart (download below, upload on top). [selected] highlights one
 * bar; tapping a bar reports its index.
 */
@Composable
fun UsageBars(
    rx: List<Long>,
    tx: List<Long>,
    selected: Int?,
    onSelect: (Int?) -> Unit,
    modifier: Modifier = Modifier,
    rxColor: Color = Brand.Cyan,
    txColor: Color = Brand.Violet,
) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val glass = LocalGlass.current
    val n = rx.size
    val current by rememberUpdatedState(selected)
    val select by rememberUpdatedState(onSelect)
    Canvas(
        modifier
            .fillMaxWidth()
            .height(180.dp)
            .then(
                Modifier.pointerTapIndex(n, rtl) { i -> select(if (i == current) null else i) }
            )
    ) {
        if (n == 0) return@Canvas
        val max = (0 until n).maxOf { rx[it] + tx[it] }.coerceAtLeast(1)
        val slot = size.width / n
        val bar = (slot * 0.62f).coerceAtMost(28.dp.toPx())
        for (k in 1..3) {
            val y = size.height * k / 4f
            drawLine(glass.text.copy(alpha = 0.06f), Offset(0f, y), Offset(size.width, y), 1f)
        }
        for (i in 0 until n) {
            val cx = if (rtl) size.width - (i + 0.5f) * slot else (i + 0.5f) * slot
            val left = cx - bar / 2
            val hRx = size.height * rx[i] / max
            val hTx = size.height * tx[i] / max
            val dim = selected != null && selected != i
            val a = if (dim) 0.35f else 1f
            val r = CornerRadius(bar / 3, bar / 3)
            if (hRx + hTx < 1f) {
                drawRoundRect(glass.text.copy(alpha = 0.10f), Offset(left, size.height - 2f), Size(bar, 2f), r)
                continue
            }
            drawRoundRect(rxColor.copy(alpha = a), Offset(left, size.height - hRx), Size(bar, hRx), r)
            if (hTx > 0.5f) drawRoundRect(txColor.copy(alpha = a), Offset(left, size.height - hRx - hTx), Size(bar, hTx), r)
        }
    }
}

/** Index of the tapped bar among [n] equal slots, honoring RTL drawing. */
private fun Modifier.pointerTapIndex(n: Int, rtl: Boolean, onTap: (Int) -> Unit) = pointerInput(n, rtl) {
    detectTapGestures { o ->
        if (n == 0) return@detectTapGestures
        val slot = size.width.toFloat() / n
        val raw = (o.x / slot).toInt().coerceIn(0, n - 1)
        onTap(if (rtl) n - 1 - raw else raw)
    }
}

/** A modal sheet that opens fully (no half-open step). */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun rememberFullSheetState(): androidx.compose.material3.SheetState = androidx.compose.material3.rememberBottomSheetState(
    androidx.compose.material3.SheetValue.Hidden,
    setOf(androidx.compose.material3.SheetValue.Hidden, androidx.compose.material3.SheetValue.Expanded),
)
