package io.github.rgoogoonani.wgclient.core

import io.github.rgoogoonani.wgclient.core.engine.EngineJson
import io.github.rgoogoonani.wgclient.core.engine.MeasureRequest
import io.github.rgoogoonani.wgclient.core.engine.ProbeResult
import io.github.rgoogoonani.wgclient.core.engine.RttStats
import io.github.rgoogoonani.wgclient.core.engine.TargetResult
import io.github.rgoogoonani.wgclient.core.games.ConfigGameResult
import io.github.rgoogoonani.wgclient.core.games.GameServers
import io.github.rgoogoonani.wgclient.core.games.Ranking
import io.github.rgoogoonani.wgclient.core.games.RegionResult
import io.github.rgoogoonani.wgclient.core.net.IpAddress
import io.github.rgoogoonani.wgclient.core.net.IranRanges
import io.github.rgoogoonani.wgclient.core.quality.Band
import io.github.rgoogoonani.wgclient.core.quality.Diagnoser
import io.github.rgoogoonani.wgclient.core.quality.Diagnosis
import io.github.rgoogoonani.wgclient.core.quality.Grade
import io.github.rgoogoonani.wgclient.core.quality.Hop
import io.github.rgoogoonani.wgclient.core.quality.HopQuality
import io.github.rgoogoonani.wgclient.core.quality.Quality
import io.github.rgoogoonani.wgclient.core.quality.RollingWindow
import io.github.rgoogoonani.wgclient.core.quality.Scale
import io.github.rgoogoonani.wgclient.core.quality.WindowStats
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class QualityAndGamesTest {
    private val dataDir = File(System.getProperty("dataDir"))

    @Test
    fun userPingScaleBoundaries() {
        val s = Scale.LOCAL_PING
        assertEquals(Band.GREEN, s.band(9.9))
        assertEquals(Band.LIME, s.band(10.0))
        assertEquals(Band.YELLOW, s.band(20.0))
        assertEquals(Band.ORANGE, s.band(30.0))
        assertEquals(Band.ORANGE, s.band(40.0)) // "above 40 is red"
        assertEquals(Band.RED, s.band(40.1))
        assertEquals(Band.GREEN, Scale.LOSS.band(0.0))
        assertEquals(Band.LIME, Scale.LOSS.band(0.5))
        assertEquals(Band.YELLOW, Scale.LOSS.band(1.0))
        assertEquals(Band.ORANGE, Scale.LOSS.band(5.0))
        assertEquals(Band.RED, Scale.LOSS.band(5.1))
        assertEquals(Band.ORANGE, Scale.JITTER.band(20.0))
        assertEquals(Band.YELLOW, Scale.REMOTE_PING.band(120.0))
    }

    @Test
    fun hopColorIsWorstOfThree() {
        assertEquals(Band.GREEN, HopQuality(5.0, 1.0, 0.0, remote = false).band)
        assertEquals(Band.RED, HopQuality(5.0, 1.0, 10.0, remote = false).band)
        assertEquals(Band.YELLOW, HopQuality(5.0, 7.0, 0.0, remote = false).band)
        assertEquals(Band.GREEN, HopQuality(55.0, 1.0, 0.0, remote = true).band)
        assertEquals(Band.RED, HopQuality(55.0, 1.0, 0.0, remote = false).band)
    }

    @Test
    fun gradesAndScore() {
        assertEquals(Grade.EXCELLENT, Quality.grade(40.0, 3.0, 0.0))
        assertEquals(Grade.GOOD, Quality.grade(40.0, 3.0, 1.0)) // any loss: not excellent
        assertEquals(Grade.FAIR, Quality.grade(100.0, 3.0, 6.0)) // >5% drops a grade
        assertEquals(Grade.POOR, Quality.grade(90.0, 3.0, 80.0)) // >=20% always poor
        assertEquals(Grade.POOR, Quality.grade(250.0, 0.0, 0.0))
        assertEquals(Grade.POOR, Quality.grade(-1.0, 0.0, 0.0))
        assertEquals(40.0 + 6.0 + 10.0, Quality.score(40.0, 3.0, 1.0))
    }

    @Test
    fun rollingWindowStats() {
        val w = RollingWindow(5)
        listOf(10.0, 12.0, null, 30.0, 11.0, 13.0).forEach { w.add(it) } // first sample falls out
        val s = w.stats()
        assertEquals(5, s.sent)
        assertEquals(4, s.received)
        assertEquals(20.0, s.lossPct)
        assertEquals(12.5, s.medianMs)
        assertEquals(11.0, s.minMs)
        assertEquals(30.0, s.maxMs)
        assertEquals(19.0, s.fluctuationMs)
        assertEquals(1, s.spikes) // 30 > 2 x 12.5
        assertEquals(13.0, s.lastMs)
        // jitter over received samples in order: |30-12|,|11-30|,|13-11| = 18,19,2 -> 13
        assertEquals(13.0, s.jitterMs)
        assertEquals(WindowStats.EMPTY, RollingWindow().stats())
        val lost = RollingWindow(3).apply { add(null); add(-1.0) }.stats()
        assertEquals(2, lost.sent)
        assertEquals(0, lost.received)
        assertEquals(100.0, lost.lossPct)
    }

    private fun window(vararg v: Double?) = RollingWindow(60).apply { v.forEach { add(it) } }.stats()
    private val good = window(5.0, 5.2, 5.1, 4.9, 5.0, 5.1)

    @Test
    fun diagnosisFindsTheFirstBadHop() {
        val badPing = window(80.0, 85.0, 82.0, 81.0, 84.0, 83.0)
        val dead = window(null, null, null, null, null, null)
        fun d(vararg h: Pair<Hop, WindowStats>, wifi: Boolean = true) =
            Diagnoser.diagnose(h.associate { it.first to (it.second to (it.first == Hop.VIA_VPN || it.first == Hop.GAME)) }, wifi)

        assertEquals(Diagnosis.MEASURING, d(Hop.ROUTER to window(1.0, 1.0)))
        assertEquals(Diagnosis.ALL_GOOD, d(Hop.ROUTER to good, Hop.IRAN to good, Hop.VPN_SERVER to good))
        assertEquals(Diagnosis.NO_NETWORK, d(Hop.ROUTER to dead, Hop.IRAN to dead))
        assertEquals(Diagnosis.WEAK_WIFI, d(Hop.ROUTER to badPing, Hop.IRAN to badPing))
        assertEquals(Diagnosis.ISP_PROBLEM, d(Hop.ROUTER to good, Hop.IRAN to badPing))
        assertEquals(Diagnosis.ISP_PROBLEM, d(Hop.IRAN to badPing, wifi = false))
        assertEquals(Diagnosis.SERVER_ROUTE, d(Hop.ROUTER to good, Hop.IRAN to good, Hop.VPN_SERVER to badPing))
        assertEquals(Diagnosis.SERVER_UNREACHABLE, d(Hop.ROUTER to good, Hop.IRAN to good, Hop.VPN_SERVER to dead))
        val farButFine = window(70.0, 71.0, 70.5, 70.2, 70.8, 70.1)
        assertEquals(
            Diagnosis.ALL_GOOD,
            d(Hop.IRAN to good, Hop.VPN_SERVER to good, Hop.VIA_VPN to farButFine, wifi = false)
        )
        val farAndSlow = window(300.0, 310.0, 305.0, 302.0, 308.0, 301.0)
        assertEquals(Diagnosis.SERVER_UPLINK, d(Hop.IRAN to good, Hop.VPN_SERVER to good, Hop.VIA_VPN to farAndSlow))
        val farGame = window(250.0, 251.0, 252.0, 250.0, 251.0, 250.0)
        assertEquals(Diagnosis.GAME_ROUTE, d(Hop.IRAN to good, Hop.VPN_SERVER to good, Hop.VIA_VPN to farButFine, Hop.GAME to farGame))
        // Big swings on the router hop are weak Wi-Fi; rare spikes with low jitter are "unstable".
        val swinging = window(5.0, 5.0, 25.0, 5.0, 5.0, 26.0, 5.0, 5.0)
        assertEquals(Diagnosis.WEAK_WIFI, d(Hop.ROUTER to swinging, Hop.IRAN to good))
        val spiky = window(5.0, 5.0, 12.0, 5.0, 5.0, 5.0, 5.0, 5.0, 5.0, 5.0)
        assertEquals(Diagnosis.UNSTABLE, d(Hop.ROUTER to good, Hop.IRAN to spiky))
    }

    @Test
    fun bundledGameListParsesForBothPlatforms() {
        val list = assertNotNull(GameServers.parse(File(dataDir, "game-servers.json").readText()))
        assertEquals(1, list.version)
        val android = list.forPlatform("android")
        assertTrue(android.size >= 10, "android games: ${android.size}")
        val pubg = assertNotNull(list.game("pubg-mobile"))
        assertTrue("android" in pubg.platforms && "windows" in pubg.platforms)
        assertTrue("com.tencent.ig" in pubg.androidPackages)
        val me = pubg.regions.first { it.id == "middle-east" }
        assertTrue(me.targets.any { it.udpEcho == 7770 })
        assertEquals("پابجی موبایل", pubg.name.pick("fa"))
        assertEquals("PUBG Mobile", pubg.name.pick("en"))
        val cs2 = assertNotNull(list.game("cs2"))
        assertTrue(cs2.isValveSdr && cs2.regions.isEmpty())
        list.games.flatMap { it.regions }.flatMap { it.targets }.forEach {
            assertTrue(it.icmp || it.udpEcho > 0 || it.tcpPorts.isNotEmpty(), it.toString())
        }
    }

    @Test
    fun gameListRejectsFutureVersionsAndJunk() {
        assertNull(GameServers.parse("""{"version":2,"games":[{"id":"x","name":{"en":"x"},"regions":[]}]}"""))
        assertNull(GameServers.parse("not json"))
        assertNull(GameServers.parse("""{"version":1,"games":[]}"""))
        val tolerant = GameServers.parse(
            """{"version":1,"updated":"2027-01-01","extra":true,"games":[
              {"id":"a","name":{"en":"A"},"platforms":["android"],"newKey":1,"regions":[
                {"id":"r","name":{"en":"R"},"targets":[{"host":"h","icmp":true,"note":"future"},{"host":"","icmp":true},{"host":"n"}]}]},
              {"id":"b","name":{"en":"B"},"regions":[{"id":"r","name":{"en":"R"},"targets":[]}]}]}"""
        )
        assertNotNull(tolerant)
        assertEquals(listOf("a"), tolerant.games.map { it.id }) // b has no usable target
        assertEquals(listOf("h"), tolerant.games[0].regions[0].targets.map { it.host })
        val old = GameServers.parse(File(dataDir, "game-servers.json").readText())
        assertEquals(tolerant, GameServers.newer(old, tolerant))
        assertEquals(old, GameServers.newer(old, null))
    }

    @Test
    fun valveSdrRegions() {
        val sdr = """{"revision":1234,"pops":{
            "fra":{"desc":"Frankfurt (Germany)","relays":[{"ipv4":"155.133.226.1","port_range":[27015,27060]},{"ipv4":"155.133.226.2"},{"ipv4":"155.133.226.3"}]},
            "dxb":{"desc":"Dubai (UAE)","relays":[{"ipv4":"185.25.183.1"}]},
            "xyz":{"desc":"No relays","service_address_ranges":["1.2.3.0/24"]}}}"""
        val regions = GameServers.regionsFromValveSdr(sdr)
        assertEquals(listOf("sdr-dxb", "sdr-fra"), regions.map { it.id })
        assertEquals(2, regions[1].targets.size)
        assertEquals("دبی", regions[0].name.fa)
        assertEquals(1234, GameServers.valveSdrRevision(sdr))
        assertTrue(GameServers.regionsFromValveSdr("garbage").isEmpty())
    }

    private fun result(score: Double, jitter: Double = 1.0, loss: Double = 0.0, method: String = "icmp") = TargetResult(
        host = "h", scoreMs = score, method = method,
        icmp = RttStats(sent = 5, received = 5, medianMs = score, jitterMs = jitter, lossPct = loss),
    )

    @Test
    fun regionUsesBestTargetAndConfigsRankBySmartScore() {
        val list = assertNotNull(GameServers.parse(File(dataDir, "game-servers.json").readText()))
        val regions = list.game("pubg-mobile")!!.regions.take(2)
        val flat = regions.flatMap { r -> r.targets.mapIndexed { i, _ -> if (i == 0) result(-1.0, method = "") else result(50.0 + i) } }
        val split = RegionResult.split(regions, flat)
        assertEquals(2, split.size)
        assertEquals(51.0, split[0].medianMs)

        val a = ConfigGameResult("A", RegionResult(regions[0], listOf(result(40.0, jitter = 20.0))))   // 80
        val b = ConfigGameResult("B", RegionResult(regions[0], listOf(result(60.0, jitter = 1.0))))    // 62
        val c = ConfigGameResult("C", RegionResult(regions[0], listOf(result(-1.0, method = ""))))
        val d = ConfigGameResult<String>("D", null, error = "handshake")
        val e = ConfigGameResult("E", RegionResult(regions[0], listOf(result(58.0, jitter = 2.0))))    // 62, more jitter
        assertEquals(listOf("B", "E", "A", "C", "D"), Ranking.rank(listOf(a, b, c, d, e)).map { it.config })
        assertFalse(c.result!!.reachable)
    }

    @Test
    fun iranRangesParseAndMatch() {
        val nets = IranRanges.parse(File(dataDir, "iran-ips.txt").readText())
        assertTrue(IranRanges.looksValid(nets))
        assertTrue(IranRanges.contains(nets, IpAddress.parse("2.176.10.1")!!))
        assertFalse(IranRanges.contains(nets, IpAddress.parse("8.8.8.8")!!))
        assertFalse(IranRanges.looksValid(IranRanges.parse("# nothing\n1.2.3.0/24\nbogus\n")))
    }

    @Test
    fun engineJsonShapes() {
        val req = EngineJson.json.encodeToString(MeasureRequest.serializer(), MeasureRequest(listOf(), bypassVpn = true))
        assertTrue("\"options\"" in req && "\"bypassVpn\":true" in req, req)
        val res = EngineJson.json.decodeFromString(
            ProbeResult.serializer(),
            """{"ok":true,"handshakeMs":120,"delayMs":-1,"targets":[{"host":"x","udp":{"sent":5,"received":4,"medianMs":33.5},"scoreMs":33.5,"method":"udp","future":1}]}"""
        )
        assertEquals(33.5, res.targets[0].chosen!!.medianMs)
        assertTrue(res.targets[0].reachable)
    }
}
