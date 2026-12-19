package io.github.rgoogoonani.wgclient.core

import io.github.rgoogoonani.wgclient.core.apps.AppFacts
import io.github.rgoogoonani.wgclient.core.apps.AppPreset
import io.github.rgoogoonani.wgclient.core.apps.AppPresetMatcher
import io.github.rgoogoonani.wgclient.core.stats.ByteFormat
import io.github.rgoogoonani.wgclient.core.stats.CounterTracker
import io.github.rgoogoonani.wgclient.core.stats.SpeedMeter
import io.github.rgoogoonani.wgclient.core.stats.UsageBuckets
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class UsageAndPresetsTest {

    @Test
    fun counterDeltasSurviveResets() {
        val t = CounterTracker()
        assertEquals(CounterTracker.Delta(100, 50), t.update(100, 50))
        assertEquals(CounterTracker.Delta(20, 0), t.update(120, 50))
        // Tunnel recreated -> counters restart from zero.
        assertEquals(CounterTracker.Delta(10, 5), t.update(10, 5))
        assertTrue(t.update(10, 5).isZero)
    }

    @Test
    fun localDaysInTehranUseHalfHourOffset() {
        val tehran = ZoneId.of("Asia/Tehran") // UTC+3:30
        // 2026-12-18 20:45 UTC == 2026-12-19 00:15 in Tehran.
        val t = java.time.Instant.parse("2026-12-18T20:45:00Z").toEpochMilli()
        assertEquals(20261219, UsageBuckets.dayKey(t, tehran))
        assertEquals(20261218, UsageBuckets.dayKey(t, ZoneId.of("UTC")))
        // Bucket boundaries align with local midnight in Tehran (5 minute grid).
        val midnight = UsageBuckets.startOfDayMillis(LocalDate.of(2026, 12, 19), tehran)
        assertEquals(midnight, UsageBuckets.bucketStart(midnight + 299_999))
    }

    @Test
    fun denseDaysFillsGaps() {
        val d = UsageBuckets.denseDays(
            mapOf(20261201 to (10L to 1L), 20261203 to (5L to 5L)),
            LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 4),
        )
        assertEquals(listOf(10L, 0L, 5L, 0L), d.map { it.second })
        assertEquals(LocalDate.of(2026, 12, 4), UsageBuckets.dayFromKey(20261204))
    }

    @Test
    fun byteFormatting() {
        assertEquals("512 B", ByteFormat.format(512))
        assertEquals("2 KB", ByteFormat.format(2048))
        assertEquals("1.5 MB", ByteFormat.format(1_572_864))
        assertEquals("12.3 GB", ByteFormat.format((12.3 * 1024 * 1024 * 1024).toLong()))
        assertEquals("۱٫۵ MB", ByteFormat.format(1_572_864, Locale.forLanguageTag("fa-IR")))
    }

    @Test
    fun speedMeterSmooths() {
        val m = SpeedMeter(alpha = 1.0)
        m.add(CounterTracker.Delta(0, 0), 0)
        m.add(CounterTracker.Delta(2000, 1000), 2000)
        assertEquals(1000.0, m.rxPerSec)
        assertEquals(500.0, m.txPerSec)
    }

    @Test
    fun presets() {
        val apps = listOf(
            AppFacts("com.discord", "Discord"),
            AppFacts("org.telegram.messenger", "Telegram"),
            AppFacts("org.telegram.plus", "Plus"),
            AppFacts("com.some.game", "Some game", isGameCategory = true),
            AppFacts("com.tencent.ig", "PUBG"),
            AppFacts("com.example.browser", "My Browser", isBrowser = true),
            AppFacts("com.instagram.android", "Instagram"),
            AppFacts("com.bank.app", "Bank"),
        )
        assertEquals(setOf("com.discord"), AppPresetMatcher.select(AppPreset.DISCORD, apps))
        assertEquals(setOf("org.telegram.messenger", "org.telegram.plus"), AppPresetMatcher.select(AppPreset.TELEGRAM, apps))
        assertEquals(setOf("com.some.game", "com.tencent.ig"), AppPresetMatcher.select(AppPreset.GAMES, apps))
        assertEquals(setOf("com.example.browser"), AppPresetMatcher.select(AppPreset.BROWSERS, apps))
        assertEquals(setOf("com.instagram.android"), AppPresetMatcher.select(AppPreset.SOCIAL, apps))
        assertTrue(AppPreset.entries.none { AppPresetMatcher.matches(it, apps.last()) })
    }
}
