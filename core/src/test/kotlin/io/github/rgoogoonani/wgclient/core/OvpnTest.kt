package io.github.rgoogoonani.wgclient.core

import io.github.rgoogoonani.wgclient.core.config.ConfigException
import io.github.rgoogoonani.wgclient.core.config.ConfigIssue.Code
import io.github.rgoogoonani.wgclient.core.config.ovpn.OvpnManagement
import io.github.rgoogoonani.wgclient.core.config.ovpn.OvpnManagement.Event
import io.github.rgoogoonani.wgclient.core.config.ovpn.OvpnParser
import io.github.rgoogoonani.wgclient.core.config.ovpn.OvpnProfile
import io.github.rgoogoonani.wgclient.core.config.ovpn.OvpnRemote
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OvpnTest {

    @Test
    fun tokenizerFollowsOpenVpnRules() {
        assertEquals(listOf("remote", "a.b", "1194"), OvpnParser.tokenize("  remote a.b   1194 # comment"))
        assertEquals(listOf("setenv", "X", "a b"), OvpnParser.tokenize("setenv X \"a b\""))
        assertEquals(listOf("x", "it's"), OvpnParser.tokenize("x \"it's\""))
        assertEquals(listOf("x", "a\\b"), OvpnParser.tokenize("x 'a\\b'"))
        assertEquals(listOf("x", "a b"), OvpnParser.tokenize("x a\\ b"))
        assertEquals(emptyList(), OvpnParser.tokenize("; whole line comment"))
        assertEquals(listOf("route", "10.0.0.0"), OvpnParser.tokenize("route 10.0.0.0 ;rest"))
        assertNull(OvpnParser.tokenize("x \"unterminated"))
        for (t in listOf("plain", "with space", "q\"uote", "back\\slash", "#hash")) {
            assertEquals(listOf("k", t), OvpnParser.tokenize("k " + OvpnParser.quote(t)), t)
        }
    }

    @Test
    fun detection() {
        assertTrue(OvpnParser.looksLikeOvpn(TestData.ovpnInline))
        assertFalse(OvpnParser.looksLikeOvpn(TestData.plainWg))
        assertFalse(OvpnParser.looksLikeOvpn("just some notes\nremote control"))
    }

    @Test
    fun inlineProfileIsSanitized() {
        val p = OvpnProfile.build(TestData.ovpnInline)
        assertEquals(
            listOf(OvpnRemote("vpn1.example.com", 1194, "udp"), OvpnRemote("198.51.100.20", 443, "tcp")),
            p.remotes,
        )
        assertTrue(p.needsUserPass)
        assertFalse(p.needsPrivateKeyPassword)
        val text = p.text
        for (removed in listOf("script-security", "\nup ", "\ndown ", "block-outside-dns")) {
            assertFalse(text.contains(removed), "should remove $removed:\n$text")
        }
        assertTrue(text.contains("verb 4\n"), "verbosity is capped")
        assertTrue(text.contains("<ca>\n-----BEGIN CERTIFICATE-----"))
        assertTrue(text.contains("</tls-crypt>"))
        assertTrue(text.contains("auth-retry none"))
        assertTrue(p.warnings.count { it.code == Code.OVPN_REMOVED_OPTION } >= 4)
        // The sanitized text must parse again and keep the same remotes.
        assertEquals(p.remotes, OvpnProfile.build(text).remotes)
    }

    @Test
    fun referencedFilesAreInlined() {
        val files = mapOf(
            "ca.crt" to TestData.CA, "client.crt" to TestData.CA, "keys/client.key" to "-----BEGIN PRIVATE KEY-----\nAA\n-----END PRIVATE KEY-----\n",
            "ta.key" to TestData.TA, "login.txt" to "alice\ns3cret pass\n",
        )
        val p = OvpnProfile.build(TestData.ovpnFiles) { files[it]?.toByteArray() }
        val t = p.text
        assertTrue(t.contains("<ca>") && t.contains("<cert>") && t.contains("<key>") && t.contains("<tls-auth>"), t)
        assertTrue(t.contains("key-direction 1"))
        assertFalse(t.contains("ca ca.crt"))
        assertEquals("alice", p.embeddedUsername)
        assertEquals("s3cret pass", p.embeddedPassword)
        assertFalse(t.contains("s3cret"), "password must not be written into the config")
        assertTrue(t.contains("allow-compression asym"))
        assertTrue(t.contains("providers legacy default"), "BF-CBC needs the OpenSSL legacy provider")
    }

    @Test
    fun missingFilesAndTapAreErrors() {
        val e = assertFailsWith<ConfigException> { OvpnProfile.build(TestData.ovpnFiles) }
        assertTrue(e.issues.any { it.code == Code.OVPN_MISSING_FILE && it.detail == "ca.crt" })
        val tap = assertFailsWith<ConfigException> { OvpnProfile.build(TestData.ovpnInline.replace("dev tun", "dev tap")) }
        assertTrue(tap.issues.any { it.code == Code.OVPN_TAP_UNSUPPORTED })
        val noRemote = assertFailsWith<ConfigException> {
            OvpnProfile.build(TestData.ovpnInline.lines().filterNot { it.startsWith("remote ") }.joinToString("\n"))
        }
        assertTrue(noRemote.issues.any { it.code == Code.OVPN_NO_REMOTE })
        val server = assertFailsWith<ConfigException> { OvpnProfile.build("server 10.8.0.0 255.255.255.0\ndev tun\nremote x 1") }
        assertTrue(server.issues.any { it.code == Code.OVPN_NOT_CLIENT })
    }

    @Test
    fun connectionBlocksAndInlineCredentials() {
        val text = """
            dev tun
            tls-client
            pull
            <connection>
            remote a.example.com 443 tcp-client
            </connection>
            <connection>
            remote b.example.com 1194
            proto udp
            </connection>
            <auth-user-pass>
            bob
            pw
            </auth-user-pass>
            <ca>
            x
            </ca>
        """.trimIndent()
        val p = OvpnProfile.build(text)
        assertEquals(listOf(OvpnRemote("a.example.com", 443, "tcp"), OvpnRemote("b.example.com", 1194, "udp")), p.remotes)
        assertEquals("bob", p.embeddedUsername)
        assertFalse(p.text.contains("<auth-user-pass>"))
        assertTrue(p.text.contains("\nauth-user-pass\n"))
        assertFalse(p.text.contains("\nclient\n"), "tls-client profiles must not get an extra 'client'")
    }

    @Test
    fun encryptedKeyNeedsPassword() {
        val text = TestData.ovpnInline + "\n<key>\n-----BEGIN ENCRYPTED PRIVATE KEY-----\nAA\n-----END ENCRYPTED PRIVATE KEY-----\n</key>\n"
        assertTrue(OvpnProfile.build(text).needsPrivateKeyPassword)
    }

    @Test
    fun runtimeConfigAddsManagement() {
        val p = OvpnProfile.build(TestData.ovpnInline)
        val rt = OvpnManagement.runtimeConfig(p, "/data/user/0/app/cache/mgmt.sock", "Green Ping Client 1.0")
        assertTrue(rt.contains("management /data/user/0/app/cache/mgmt.sock unix\nmanagement-client\n"))
        assertTrue(rt.contains("management-hold\n"))
        assertTrue(rt.contains("setenv IV_GUI_VER \"Green Ping Client 1.0\""))
    }

    @Test
    fun managementEvents() {
        assertEquals(Event.Hold("Waiting for hold release:0"), OvpnManagement.parse(">HOLD:Waiting for hold release:0"))
        assertEquals(Event.ByteCount(1234, 5678), OvpnManagement.parse(">BYTECOUNT:1234,5678"))
        assertEquals(
            Event.State("CONNECTED", "SUCCESS", "10.8.0.6", "203.0.113.5"),
            OvpnManagement.parse(">STATE:1700000000,CONNECTED,SUCCESS,10.8.0.6,203.0.113.5,1194,,"),
        )
        assertEquals(Event.NeedUserPass(null, false), OvpnManagement.parse(">PASSWORD:Need 'Auth' username/password"))
        assertEquals(
            Event.NeedUserPass("Enter OTP code", true),
            OvpnManagement.parse(">PASSWORD:Need 'Auth' username/password SC:1,Enter OTP code"),
        )
        assertEquals(Event.NeedPrivateKeyPassword, OvpnManagement.parse(">PASSWORD:Need 'Private Key' password"))
        assertEquals(Event.PasswordFailed("Auth", null), OvpnManagement.parse(">PASSWORD:Verification Failed: 'Auth'"))
        assertEquals(
            Event.NeedOk("IFCONFIG", "10.8.0.6 255.255.255.0 1500 subnet"),
            OvpnManagement.parse(">NEED-OK:Need 'IFCONFIG' confirmation MSG:10.8.0.6 255.255.255.0 1500 subnet"),
        )
        assertEquals(Event.Log('W', "a,b"), OvpnManagement.parse(">LOG:1700000000,W,a,b"))
        assertEquals(Event.Result(true, "pid=42"), OvpnManagement.parse("SUCCESS: pid=42"))
        assertEquals(Event.Fatal("boom"), OvpnManagement.parse(">FATAL:boom"))
    }

    @Test
    fun commandsAreQuoted() {
        assertEquals("password \"Auth\" \"p\\\"w\\\\d\"", OvpnManagement.cmdPassword("Auth", "p\"w\\d"))
        assertEquals("needok \"OPENTUN\" ok", OvpnManagement.cmdNeedOk("OPENTUN", "ok"))
        assertEquals("SCRV1:cHc=:MTIzNDU2", OvpnManagement.staticChallengePassword("pw", "123456"))
    }

    @Test
    fun tunSpecFromNeedOk() {
        val b = OvpnManagement.TunSpecBuilder()
        assertTrue(b.apply("IFCONFIG", "10.8.0.6 255.255.255.0 1500 subnet"))
        assertTrue(b.apply("IFCONFIG6", "fdda:d0d0:cafe:1300::1000/64 1500"))
        assertTrue(b.apply("ROUTE", "0.0.0.0 128.0.0.0 10.8.0.1"))
        assertTrue(b.apply("ROUTE", "128.0.0.0 128.0.0.0 10.8.0.1 dev wlan0"))
        assertTrue(b.apply("ROUTE6", "::/1 vpnservice-tun"))
        assertTrue(b.apply("DNSSERVER", "10.8.0.1"))
        assertTrue(b.apply("DNSSERVER", "10.8.0.1"))
        assertTrue(b.apply("DNSDOMAIN", "corp.example"))
        assertFalse(b.apply("ROUTE", "garbage"))
        assertEquals(listOf("10.8.0.6/24", "fdda:d0d0:cafe:1300::1000/64"), b.addresses.map { it.toString() })
        assertEquals(listOf("0.0.0.0/1", "128.0.0.0/1", "::/1"), b.routes.map { it.toString() })
        assertEquals(listOf("10.8.0.1"), b.dnsServers.map { it.toString() })
        assertEquals(1500, b.mtu)
        val net30 = OvpnManagement.TunSpecBuilder()
        net30.apply("IFCONFIG", "10.8.0.6 10.8.0.5 1500 net30")
        assertEquals("10.8.0.6/30", net30.addresses.single().toString())
    }
}
