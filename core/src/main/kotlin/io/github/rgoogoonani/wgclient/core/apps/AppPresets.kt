package io.github.rgoogoonani.wgclient.core.apps

/**
 * One-tap app groups for split tunneling, so beginners never have to know
 * package names. Matching combines the Play category reported by Android,
 * the system's list of browsers and curated package lists.
 */
enum class AppPreset(val id: String) {
    GAMES("games"),
    DISCORD("discord"),
    BROWSERS("browsers"),
    TELEGRAM("telegram"),
    SOCIAL("social");

    companion object {
        fun fromId(id: String) = entries.firstOrNull { it.id == id }
    }
}

/** What the platform knows about an installed app. */
data class AppFacts(
    val packageName: String,
    val label: String,
    /** True if Android reports CATEGORY_GAME / FLAG_IS_GAME. */
    val isGameCategory: Boolean = false,
    /** True if the app handles http(s) links as a browser. */
    val isBrowser: Boolean = false,
)

object AppPresetMatcher {

    val DISCORD = setOf("com.discord")

    val TELEGRAM = setOf(
        "org.telegram.messenger", "org.telegram.messenger.web", "org.telegram.messenger.beta",
        "org.telegram.plus", "org.thunderdog.challegram", "tw.nekomimi.nekogram", "xyz.nextalone.nagram",
        "org.telegram.mdgram", "app.nicegram", "com.iMe.android", "org.forkgram.messenger",
        "com.exteragram.messenger", "uz.unnarsx.cherrygram", "it.octogram.android", "org.vidogram.messenger",
        "com.hanista.mobogram", "ir.ilmili.telegraph", "com.radolyn.ayugram", "ir.persianfox.messenger",
    )

    val BROWSERS = setOf(
        "com.android.chrome", "com.chrome.beta", "com.chrome.dev", "org.mozilla.firefox", "org.mozilla.firefox_beta",
        "org.mozilla.focus", "com.brave.browser", "com.opera.browser", "com.opera.mini.native", "com.opera.gx",
        "com.microsoft.emmx", "com.sec.android.app.sbrowser", "com.vivaldi.browser", "com.duckduckgo.mobile.android",
        "com.kiwibrowser.browser", "com.UCMobile.intl", "com.mi.globalbrowser", "com.yandex.browser",
        "org.torproject.torbrowser", "mark.via.gp", "com.android.browser", "com.huawei.browser",
    )

    val GAMES = setOf(
        "com.tencent.ig", "com.pubg.imobile", "com.pubg.krmobile", "com.vng.pubgmobile", "com.rekoo.pubgm",
        "com.tencent.tmgp.pubgmhd", "com.activision.callofduty.shooter", "com.activision.callofduty.warzone",
        "com.garena.game.codm", "com.dts.freefireth", "com.dts.freefiremax", "com.mobile.legends",
        "com.supercell.clashofclans", "com.supercell.clashroyale", "com.supercell.brawlstars", "com.supercell.squad",
        "com.miHoYo.GenshinImpact", "com.HoYoverse.hkrpgoversea", "com.HoYoverse.Nap", "com.roblox.client",
        "com.mojang.minecraftpe", "com.ea.gp.fifamobile", "com.ea.gp.apexlegendsmobilefps", "com.epicgames.fortnite",
        "com.riotgames.league.wildrift", "com.riotgames.league.teamfighttactics", "com.levelinfinite.sgameGlobal",
        "com.netease.newspike", "com.innersloth.spacemafia", "com.kiloo.subwaysurf", "com.king.candycrushsaga",
        "com.gameloft.android.ANMP.GloftA9HM", "com.konami.pesam", "jp.konami.pesam", "com.ubisoft.rainbowsixmobile",
        "com.blizzard.diablo.immortal", "com.YoStarEN.Arknights", "com.nianticlabs.pokemongo", "com.valvesoftware.android.steam.community",
        "com.tencent.lolm", "com.proximabeta.mf.uamo", "com.gravity.romg", "com.farsgame.dooz",
    )

    val SOCIAL = setOf(
        "com.instagram.android", "com.instagram.lite", "com.whatsapp", "com.whatsapp.w4b",
        "com.google.android.youtube", "app.revanced.android.youtube", "com.twitter.android", "com.zhiliaoapp.musically",
        "com.ss.android.ugc.trill", "com.facebook.katana", "com.facebook.orca", "com.facebook.lite", "com.reddit.frontpage",
        "com.spotify.music", "com.snapchat.android", "com.linkedin.android", "com.pinterest", "com.twitch.android.app",
        "org.thoughtcrime.securesms", "com.viber.voip", "com.skype.raider", "us.zoom.videomeetings", "com.threads.android",
        "com.google.android.apps.youtube.music", "com.soundcloud.android", "tv.twitch.android.app",
    )

    fun matches(preset: AppPreset, app: AppFacts): Boolean {
        val p = app.packageName
        return when (preset) {
            AppPreset.DISCORD -> p in DISCORD || p.startsWith("com.discord")
            AppPreset.TELEGRAM -> p in TELEGRAM ||
                (p.contains("telegram", ignoreCase = true) && !p.contains("desktop", true))
            AppPreset.BROWSERS -> app.isBrowser || p in BROWSERS
            AppPreset.GAMES -> app.isGameCategory || p in GAMES
            AppPreset.SOCIAL -> p in SOCIAL
        }
    }

    fun select(preset: AppPreset, apps: List<AppFacts>): Set<String> =
        apps.filter { matches(preset, it) }.mapTo(LinkedHashSet()) { it.packageName }
}
