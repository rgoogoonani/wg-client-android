package io.github.rgoogoonani.wgclient.core

import io.github.rgoogoonani.wgclient.core.config.ConfigIssue.Code
import io.github.rgoogoonani.wgclient.core.config.wg.AwgParam
import io.github.rgoogoonani.wgclient.core.config.wg.Endpoint
import io.github.rgoogoonani.wgclient.core.config.wg.WgKey
import io.github.rgoogoonani.wgclient.core.config.wg.WgParser
import io.github.rgoogoonani.wgclient.core.config.wg.WgUapi
import io.github.rgoogoonani.wgclient.core.net.IpAddress
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WgConfigTest {

    private fun hex(b64: String) = WgKey.parse(b64)!!.toHex()

    @Test
    fun keys() {
        val k = WgKey.parse(TestData.PRIV)!!
        assertEquals(TestData.PRIV, k.toBase64())
        assertEquals(k, WgKey.parse(k.toHex()))
        assertNull(WgKey.parse("short="))
        assertNull(WgKey.parse("!".repeat(43) + "="))
    }

    @Test
    fun endpoints() {
        assertEquals(Endpoint("vpn.example.com", 51820), Endpoint.parse("vpn.example.com:51820"))
        assertEquals(Endpoint("2001:db8::1", 443), Endpoint.parse("[2001:db8::1]:443"))
        assertEquals("[2001:db8::1]:443", Endpoint("2001:db8::1", 443).toString())
        for (bad in listOf("2001:db8::1:443", "host", "host:0", "host:70000", "1.2.3:80", ":80", "ex ample.com:1")) {
            assertNull(Endpoint.parse(bad), bad)
        }
    }

    @Test
    fun plainWireGuard() {
        val r = WgParser.parse(TestData.plainWg)
        val c = r.getOrThrow()
        assertFalse(c.isAmnezia)
        assertNull(c.awgLevel)
        assertEquals(listOf("10.66.66.2/32", "fd42:42:42::2/128"), c.iface.addresses.map { it.toString() })
        assertEquals(listOf("1.1.1.1", "2606:4700:4700::1111"), c.iface.dnsServers.map { it.toString() })
        assertEquals(1420, c.iface.mtu)
        assertEquals(Endpoint("vpn.example.com", 51820), c.peers.single().endpoint)
        assertEquals("25", c.peers.single().persistentKeepalive)
        assertTrue(c.isFullTunnelV4)
        assertTrue(r.issues.isEmpty(), r.issues.toString())
    }

    @Test
    fun awgLevelsAreDetected() {
        assertEquals("1.0", WgParser.parse(TestData.awg10).getOrThrow().awgLevel)
        assertEquals("1.5", WgParser.parse(TestData.awg15).getOrThrow().awgLevel)
        assertEquals("2.0", WgParser.parse(TestData.awg20).getOrThrow().awgLevel)
        assertEquals("3.1", WgParser.parse(TestData.awg31).getOrThrow().awgLevel)
    }

    @Test
    fun legacyKeysAndTagsBecomeWarnings() {
        val r = WgParser.parse(TestData.awg15)
        val c = r.getOrThrow()
        val codes = r.warnings.map { it.code to it.key }
        assertTrue(Code.DEPRECATED_KEY to "J1" in codes, codes.toString())
        assertTrue(Code.DEPRECATED_KEY to "Itime" in codes, codes.toString())
        assertTrue(r.warnings.any { it.code == Code.UNSUPPORTED_TAG && it.detail == "<c>" })
        // <c> removed, other tags kept and normalized.
        assertEquals("<b 0xc700000001><r 16><t>", c.iface.awg[AwgParam.I1])
        assertEquals("2001:db8::7", c.peers.single().endpoint?.host)
    }

    @Test
    fun rangesAreNormalized() {
        val c = WgParser.parse(TestData.awg20).getOrThrow()
        assertEquals("300000-400000", c.iface.awg[AwgParam.H2])
        assertEquals("20-30", c.peers.single().persistentKeepalive)
    }

    @Test
    fun awg31Values() {
        val c = WgParser.parse(TestData.awg31).getOrThrow()
        assertEquals(hex(TestData.HPK), c.iface.awg[AwgParam.HEADER_PROTECTION_KEY])
        assertEquals("true", c.iface.awg[AwgParam.RANDOM_TRAILERS])
        assertEquals("true", c.iface.awg[AwgParam.DISABLE_COOKIES])
        assertEquals("0-32", c.iface.awg[AwgParam.CONTENT_PADDING_ADDITION])
    }

    @Test
    fun lenientFormatting() {
        val messy = "\uFEFF# exported\r\n[interface]\r\nprivatekey=${TestData.PRIV}\r\naddress = 10.0.0.2/32 # me\r\n" +
            "ADDRESS = fd00::2/128\r\nPostUp = iptables -A FORWARD\r\n; comment\r\n\r\n[PEER]\r\n" +
            "publickey = ${TestData.PUB}\r\nallowedips = 0.0.0.0/1,128.0.0.0/1\r\nendpoint = 1.2.3.4:51820\r\n"
        val r = WgParser.parse(messy)
        val c = r.getOrThrow()
        assertEquals(2, c.iface.addresses.size)
        assertEquals(2, c.peers.single().allowedIps.size)
        assertTrue(r.warnings.any { it.code == Code.IGNORED_KEY })
    }

    @Test
    fun errorsAreSpecific() {
        fun codes(text: String) = WgParser.parse(text).errors.map { it.code }.toSet()
        assertEquals(setOf(Code.EMPTY), codes("  \n"))
        assertTrue(Code.NOT_A_CONFIG in codes("hello world = 1\n[Foo]"))
        val base = TestData.plainWg
        assertTrue(Code.INVALID_KEY in codes(base.replace(TestData.PRIV, "abc")))
        assertTrue(Code.MISSING_PRIVATE_KEY in codes(base.lines().filterNot { it.startsWith("PrivateKey") }.joinToString("\n")))
        assertTrue(Code.MISSING_ADDRESS in codes(base.lines().filterNot { it.startsWith("Address") }.joinToString("\n")))
        assertTrue(Code.INVALID_ADDRESS in codes(base.replace("10.66.66.2/32", "10.66.66.300/32")))
        assertTrue(Code.INVALID_ENDPOINT in codes(base.replace("vpn.example.com:51820", "vpn.example.com")))
        assertTrue(Code.NO_PEERS in codes(base.substringBefore("[Peer]")))
        assertTrue(Code.MISSING_ENDPOINT in codes(base.lines().filterNot { it.startsWith("Endpoint") }.joinToString("\n")))
        assertTrue(Code.INVALID_MTU in codes(base.replace("MTU = 1420", "MTU = 70000")))
        assertTrue(Code.HEADERS_OVERLAP in codes(TestData.awg20.replace("H2 = 300000 - 400000", "H2 = 150000-160000")))
        // A single H range covering a default type (1..4) also overlaps, as in the engine.
        assertTrue(Code.HEADERS_OVERLAP in codes(base.replace("MTU = 1420", "MTU = 1420\nH1 = 1-10")))
        assertTrue(Code.HEADERS_OVERLAP !in codes(base.replace("MTU = 1420", "MTU = 1420\nH1 = 100-200")))
        assertTrue(Code.JUNK_MIN_GT_MAX in codes(TestData.awg10.replace("Jmin = 40", "Jmin = 400")))
        assertTrue(Code.HEADER_PROTECTION_NEEDS_PADDING in codes(TestData.awg31.replace("S4 = 12", "S4 = 4")))
        assertTrue(Code.INVALID_TAGS in codes(TestData.awg20.replace("<rd 4>", "<rd 4")))
        assertTrue(Code.INVALID_TAGS in codes(TestData.awg20.replace("<r 16>", "<r 5000>")))
        assertTrue(Code.INVALID_RANGE in codes(TestData.awg20.replace("100000-200000", "200000-100000")))
        assertTrue(Code.INVALID_NUMBER in codes(TestData.awg10.replace("S1 = 52", "S1 = 70000")))
        assertTrue(Code.INVALID_BOOL in codes(TestData.awg31.replace("RandomTrailers = on", "RandomTrailers = maybe")))
        assertTrue(Code.DUPLICATE_PEER in codes(base + "\n[Peer]\nPublicKey = ${TestData.PUB}\nAllowedIPs = 10.0.0.0/8\n"))
        assertTrue(Code.KEY_OUTSIDE_SECTION in codes("Foo = bar\n$base"))
    }

    @Test
    fun uapiForPlainWireGuardIsExact() {
        val c = WgParser.parse(TestData.plainWg).getOrThrow()
        val uapi = WgUapi.toUapi(c) { host -> if (host == "vpn.example.com") IpAddress.parse("203.0.113.9") else IpAddress.parse(host) }
        val expected = """
            private_key=${hex(TestData.PRIV)}
            replace_peers=true
            public_key=${hex(TestData.PUB)}
            preshared_key=${hex(TestData.PSK)}
            endpoint=203.0.113.9:51820
            persistent_keepalive_interval=25
            replace_allowed_ips=true
            allowed_ip=0.0.0.0/0
            allowed_ip=::/0

        """.trimIndent()
        assertEquals(expected, uapi)
    }

    @Test
    fun uapiOrderAndNoBlankLines() {
        val c = WgParser.parse(TestData.awg31).getOrThrow()
        val uapi = WgUapi.toUapi(c)
        assertFalse(uapi.contains("\n\n"), "blank line would end the UAPI operation early")
        val keys = uapi.lines().filter { it.isNotEmpty() }.map { it.substringBefore('=') }
        assertTrue(keys.indexOf("header_protection_key") < keys.indexOf("public_key"))
        assertEquals("private_key", keys.first())
        assertTrue("random_trailers" in keys && "disable_cookies" in keys && "content_padding_addition" in keys)
    }

    @Test
    fun ipv6EndpointIsBracketed() {
        val c = WgParser.parse(TestData.awg15).getOrThrow()
        assertTrue(WgUapi.toUapi(c).contains("endpoint=[2001:db8::7]:443\n"))
    }

    @Test
    fun unresolvedHostnameFails() {
        val c = WgParser.parse(TestData.plainWg).getOrThrow()
        assertFailsWith<WgUapi.UnresolvedEndpointException> { WgUapi.toUapi(c) { null } }
    }

    @Test
    fun statsParsing() {
        val dump = "private_key=00\nlisten_port=4000\npublic_key=aa\nendpoint=1.2.3.4:51820\nlast_handshake_time_sec=1700000000\n" +
            "last_handshake_time_nsec=500000000\nrx_bytes=1234\ntx_bytes=5678\npublic_key=bb\nrx_bytes=1\ntx_bytes=2\nerrno=0\n"
        assertEquals(0, WgUapi.unansweredHandshakes(dump))
        assertEquals(4, WgUapi.unansweredHandshakes(dump + "\nunanswered_handshakes=4\n"))
        val s = WgUapi.parseStats(dump)
        assertEquals(2, s.size)
        assertEquals(1234, s[0].rxBytes)
        assertEquals(5678, s[0].txBytes)
        assertEquals(1_700_000_000_500L, s[0].lastHandshakeMillis)
        assertEquals(0, s[1].lastHandshakeMillis)
    }

    /**
     * Writes UAPI strings for every sample so the Go engine tests can verify
     * the engine accepts exactly what we generate (see awgcore TestGoldenUAPI).
     */
    @Test
    fun writeGoldenUapiFiles() {
        val dir = System.getProperty("goldenDir")?.let(::File) ?: return
        dir.mkdirs()
        val samples = mapOf(
            "plain-wireguard" to TestData.plainWg, "awg-1.0" to TestData.awg10, "awg-1.5" to TestData.awg15,
            "awg-2.0" to TestData.awg20, "awg-3.1" to TestData.awg31,
        )
        for ((name, text) in samples) {
            val uapi = WgUapi.toUapi(WgParser.parse(text).getOrThrow()) { IpAddress.parse(it) ?: IpAddress.parse("192.0.2.1") }
            File(dir, "$name.uapi").writeText(uapi)
        }
        assertNotNull(dir.listFiles()?.takeIf { it.size >= samples.size })
    }
}
