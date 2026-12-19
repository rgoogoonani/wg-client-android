package io.github.rgoogoonani.wgclient.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.res.stringResource
import io.github.rgoogoonani.wgclient.R
import io.github.rgoogoonani.wgclient.core.quality.Band
import io.github.rgoogoonani.wgclient.core.quality.Diagnosis
import io.github.rgoogoonani.wgclient.core.quality.Grade
import io.github.rgoogoonani.wgclient.core.quality.Hop
import io.github.rgoogoonani.wgclient.core.stats.ByteFormat
import io.github.rgoogoonani.wgclient.engine.EngineError
import io.github.rgoogoonani.wgclient.ui.theme.Brand
import java.text.NumberFormat
import java.util.Locale

/** Locale of the current UI (follows the per-app language, unlike Locale.getDefault on old Androids). */
@Composable
@ReadOnlyComposable
fun uiLocale(): Locale = LocalConfiguration.current.locales[0] ?: Locale.getDefault()

/** "fa" or "en", matching the strings on screen (for game and region names). */
@Composable
fun uiLang(): String = if (uiLocale().language == "fa") "fa" else "en"

/**
 * " · " between parts of a line. In Persian a right-to-left mark keeps a
 * number from sticking to a Latin word before it ("WireGuard · ۴ گیگابایت").
 */
@Composable
@ReadOnlyComposable
fun dot(): String = if (LocalLayoutDirection.current == LayoutDirection.Rtl) "\u200F · \u200F" else " · "

fun number(v: Double, locale: Locale, decimals: Int = 0): String {
    val nf = NumberFormat.getNumberInstance(locale)
    nf.maximumFractionDigits = decimals
    nf.minimumFractionDigits = 0
    return nf.format(v)
}

fun number(v: Long, locale: Locale): String = NumberFormat.getIntegerInstance(locale).format(v)

/** Milliseconds: one decimal under 10 ms (the user's scale starts there), none above. */
@Composable
fun msText(ms: Double): String {
    val locale = uiLocale()
    return stringResource(R.string.ms_value, number(ms, locale, if (ms < 10) 1 else 0))
}

@Composable
fun pctText(p: Double): String {
    val locale = uiLocale()
    val nf = NumberFormat.getPercentInstance(locale)
    nf.maximumFractionDigits = if (p > 0 && p < 10) 1 else 0
    return nf.format(p / 100.0)
}

/** Sizes with localized units; [short] keeps "MB"-style units for tight spots like speeds. */
@Composable
fun bytesText(bytes: Long, short: Boolean = false): String {
    val v = ByteFormat.of(bytes)
    if (short) return v.amountText(uiLocale()) + " " + v.unit.name
    val unit = stringResource(
        when (v.unit) {
            ByteFormat.Unit.B -> R.string.unit_b
            ByteFormat.Unit.KB -> R.string.unit_kb
            ByteFormat.Unit.MB -> R.string.unit_mb
            ByteFormat.Unit.GB -> R.string.unit_gb
            ByteFormat.Unit.TB -> R.string.unit_tb
        }
    )
    return v.amountText(uiLocale()) + " " + unit
}

@Composable
fun speedText(bps: Double): String = bytesText(bps.toLong(), short = true) + "/s"

/** 1:05:09 style, digits in the UI locale. */
fun durationText(millis: Long, locale: Locale): String {
    val s = (millis / 1000).coerceAtLeast(0)
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) String.format(locale, "%d:%02d:%02d", h, m, sec) else String.format(locale, "%02d:%02d", m, sec)
}

fun Band.color(): Color = Brand.band(this)

fun Grade.color(): Color = when (this) {
    Grade.EXCELLENT -> Color(Band.GREEN.argb)
    Grade.GOOD -> Color(Band.LIME.argb)
    Grade.FAIR -> Color(Band.ORANGE.argb)
    Grade.POOR -> Color(Band.RED.argb)
}

fun Grade.label(): Int = when (this) {
    Grade.EXCELLENT -> R.string.grade_excellent
    Grade.GOOD -> R.string.grade_good
    Grade.FAIR -> R.string.grade_fair
    Grade.POOR -> R.string.grade_poor
}

fun Hop.label(): Int = when (this) {
    Hop.ROUTER -> R.string.hop_router
    Hop.IRAN -> R.string.hop_iran
    Hop.VPN_SERVER -> R.string.hop_vpn_server
    Hop.VIA_VPN -> R.string.hop_via_vpn
    Hop.GAME -> R.string.hop_game
}

fun Diagnosis.title(): Int = when (this) {
    Diagnosis.MEASURING -> R.string.diag_measuring
    Diagnosis.ALL_GOOD -> R.string.diag_all_good
    Diagnosis.NO_NETWORK -> R.string.diag_no_network
    Diagnosis.WEAK_WIFI -> R.string.diag_weak_wifi
    Diagnosis.ISP_PROBLEM -> R.string.diag_isp_problem
    Diagnosis.SERVER_UNREACHABLE -> R.string.diag_server_unreachable
    Diagnosis.SERVER_ROUTE -> R.string.diag_server_route
    Diagnosis.SERVER_UPLINK -> R.string.diag_server_uplink
    Diagnosis.GAME_ROUTE -> R.string.diag_game_route
    Diagnosis.UNSTABLE -> R.string.diag_unstable
}

fun Diagnosis.text(): Int = when (this) {
    Diagnosis.MEASURING -> R.string.diag_measuring_text
    Diagnosis.ALL_GOOD -> R.string.diag_all_good_text
    Diagnosis.NO_NETWORK -> R.string.diag_no_network_text
    Diagnosis.WEAK_WIFI -> R.string.diag_weak_wifi_text
    Diagnosis.ISP_PROBLEM -> R.string.diag_isp_problem_text
    Diagnosis.SERVER_UNREACHABLE -> R.string.diag_server_unreachable_text
    Diagnosis.SERVER_ROUTE -> R.string.diag_server_route_text
    Diagnosis.SERVER_UPLINK -> R.string.diag_server_uplink_text
    Diagnosis.GAME_ROUTE -> R.string.diag_game_route_text
    Diagnosis.UNSTABLE -> R.string.diag_unstable_text
}

fun Diagnosis.color(): Color = when (this) {
    Diagnosis.MEASURING -> Brand.Idle
    Diagnosis.ALL_GOOD -> Brand.Connected
    Diagnosis.UNSTABLE, Diagnosis.SERVER_ROUTE, Diagnosis.GAME_ROUTE, Diagnosis.SERVER_UPLINK -> Color(Band.ORANGE.argb)
    else -> Brand.Error
}

fun EngineError?.message(): Int = when (this) {
    EngineError.CONFIG -> R.string.error_config
    EngineError.AUTH -> R.string.error_auth
    EngineError.NEEDS_CREDENTIALS -> R.string.error_needs_credentials
    EngineError.DNS -> R.string.error_dns
    EngineError.PERMISSION -> R.string.error_permission
    EngineError.HANDSHAKE_TIMEOUT -> R.string.error_timeout
    EngineError.ENGINE_MISSING, EngineError.ENGINE_CRASHED -> R.string.error_engine
    null -> R.string.error_no_config
}

fun noteLabel(note: String): Int = when (note) {
    "official" -> R.string.note_official
    "login" -> R.string.note_login
    "unverified" -> R.string.note_unverified
    else -> R.string.note_approx
}
