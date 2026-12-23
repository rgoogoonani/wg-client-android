package io.github.rgoogoonani.wgclient.core

import io.github.rgoogoonani.wgclient.core.config.Protocol
import io.github.rgoogoonani.wgclient.core.importer.AmneziaKey
import io.github.rgoogoonani.wgclient.core.importer.ConfigImporter
import io.github.rgoogoonani.wgclient.core.importer.NamedBytes
import io.github.rgoogoonani.wgclient.core.importer.SkippedFile.Reason
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ImporterTest {

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { z ->
            for ((name, data) in entries) {
                z.putNextEntry(ZipEntry(name))
                z.write(data)
                z.closeEntry()
            }
        }
        return bos.toByteArray()
    }

    private fun amneziaKey(): String {
        val awgLast = buildJsonObject { put("config", TestData.awg10.replace("DNS = 1.1.1.1, 1.0.0.1", "DNS = \$PRIMARY_DNS, \$SECONDARY_DNS")) }
        val ovpnLast = buildJsonObject { put("config", TestData.ovpnInline) }
        val root = buildJsonObject {
            put("containers", buildJsonArray {
                add(buildJsonObject {
                    put("container", "amnezia-openvpn")
                    put("openvpn", buildJsonObject { put("last_config", JsonPrimitive(ovpnLast.toString())) })
                })
                add(buildJsonObject {
                    put("container", "amnezia-awg")
                    put("awg", buildJsonObject { put("last_config", JsonPrimitive(awgLast.toString())); put("port", "39812") })
                })
                add(buildJsonObject {
                    put("container", "amnezia-xray")
                    put("xray", buildJsonObject { put("last_config", JsonPrimitive("{\"inbounds\":[]}")) })
                })
            })
            put("defaultContainer", "amnezia-awg")
            put("description", "سرور آلمان")
            put("dns1", "9.9.9.9")
            put("dns2", "149.112.112.112")
            put("hostName", "203.0.113.7")
        }
        return AmneziaKey.encode(Json.encodeToString(kotlinx.serialization.json.JsonObject.serializer(), root))
    }

    @Test
    fun amneziaKeyRoundTrip() {
        val r = AmneziaKey.decode(amneziaKey())
        assertEquals(2, r.entries.size)
        assertEquals("سرور آلمان", r.entries[0].name)
        assertEquals("amnezia-awg", r.entries[0].container)
        assertTrue(r.entries[0].config.contains("DNS = 9.9.9.9, 149.112.112.112"))
        assertEquals("سرور آلمان · OpenVPN", r.entries[1].name)
        assertEquals(listOf("amnezia-xray"), r.unsupported)
    }

    @Test
    fun uncompressedLegacyKey() {
        val json = """{"containers":[{"container":"amnezia-wireguard","wireguard":{"last_config":${JsonPrimitive("{\"config\":${JsonPrimitive(TestData.plainWg)}}")}}}],"description":"old"}"""
        val key = "vpn://" + java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(json.toByteArray())
        val r = AmneziaKey.decode(key)
        assertEquals("old", r.entries.single().name)
    }

    @Test
    fun importsPastedTextAndKeys() {
        val imp = ConfigImporter(existingNames = listOf("سرور آلمان"))
        val r = imp.importText("here are my keys:\n${amneziaKey()}\n")
        assertEquals(listOf("سرور آلمان (2)", "سرور آلمان · OpenVPN"), r.imported.map { it.name })
        assertEquals(listOf(Protocol.AMNEZIAWG, Protocol.OPENVPN), r.imported.map { it.protocol })
        assertEquals(Reason.UNSUPPORTED_PROTOCOL, r.skipped.single().reason)

        val wg = ConfigImporter().importText(TestData.plainWg, suggestedName = "Home")
        assertEquals(Protocol.WIREGUARD, wg.imported.single().protocol)
        assertEquals("Home", wg.imported.single().name)
    }

    @Test
    fun bulkZipImport() {
        val bigFile = ByteArray((ConfigImporter.MAX_FILE_BYTES + 10).toInt()) { 'a'.code.toByte() }
        val inner = zip("deep/inner.conf" to TestData.awg31.toByteArray())
        val archive = zip(
            "germany/server.conf" to TestData.awg10.toByteArray(),
            "france/server.conf" to TestData.awg20.toByteArray(),
            "wg.conf" to TestData.plainWg.toByteArray(),
            "ovpn/office.ovpn" to TestData.ovpnFiles.toByteArray(),
            "ovpn/ca.crt" to TestData.CA.toByteArray(),
            "ovpn/client.crt" to TestData.CA.toByteArray(),
            "ovpn/keys/client.key" to "-----BEGIN PRIVATE KEY-----\nAA\n-----END PRIVATE KEY-----\n".toByteArray(),
            "ovpn/ta.key" to TestData.TA.toByteArray(),
            "ovpn/login.txt" to "user\npass\n".toByteArray(),
            "keys.txt" to ("first\n" + amneziaKey() + "\n").toByteArray(),
            "nested.zip" to inner,
            "huge.conf" to bigFile,
            "broken.conf" to "[Interface]\nPrivateKey = nope\n".toByteArray(),
            "readme.pdf" to "%PDF".toByteArray(),
            "__MACOSX/._wg.conf" to byteArrayOf(0, 1, 2),
            ".DS_Store" to byteArrayOf(0, 0),
        )
        val r = ConfigImporter(existingNames = listOf("wg")).importFiles(listOf(NamedBytes("configs.zip", archive)))
        val names = r.imported.map { it.name }.sorted()
        assertEquals(
            listOf("inner", "office", "server", "server (2)", "wg (2)", "سرور آلمان", "سرور آلمان · OpenVPN").sorted(),
            names,
        )
        val office = r.imported.single { it.name == "office" }
        assertEquals(Protocol.OPENVPN, office.protocol)
        assertEquals("user", office.username)
        assertTrue(office.text.contains("<tls-auth>"))
        assertEquals("configs.zip/ovpn/office.ovpn", office.source)

        val reasons = r.skipped.associate { it.path.substringAfterLast('/') to it.reason }
        assertEquals(Reason.TOO_LARGE, reasons["huge.conf"])
        assertEquals(Reason.INVALID_CONFIG, reasons["broken.conf"])
        assertEquals(Reason.UNSUPPORTED_TYPE, reasons["readme.pdf"])
        assertTrue(r.skipped.none { it.path.contains("__MACOSX") || it.path.contains(".DS_Store") || it.path.endsWith(".crt") })
        assertTrue(r.skipped.any { it.reason == Reason.UNSUPPORTED_PROTOCOL })
    }

    @Test
    fun corruptArchive() {
        val r = ConfigImporter().importFiles(listOf(NamedBytes("bad.zip", "PK\u0003\u0004garbage".toByteArray())))
        assertTrue(r.imported.isEmpty())
        assertEquals(Reason.CORRUPT_ARCHIVE, r.skipped.single().reason)
    }

    @Test
    fun pickedFilesActAsOneFolder() {
        val r = ConfigImporter().importFiles(
            listOf(
                NamedBytes("content://x/office.ovpn", TestData.ovpnFiles.replace("ca ca.crt", "ca \"C:\\\\Users\\\\me\\\\ca.crt\"").toByteArray()),
                NamedBytes("content://x/ca.crt", TestData.CA.toByteArray()),
                NamedBytes("content://x/client.crt", TestData.CA.toByteArray()),
                NamedBytes("content://x/client.key", "-----BEGIN PRIVATE KEY-----\nAA\n-----END PRIVATE KEY-----\n".toByteArray()),
                NamedBytes("content://x/ta.key", TestData.TA.toByteArray()),
                NamedBytes("content://x/login.txt", "u\np\n".toByteArray()),
            ),
        )
        assertEquals(listOf("office"), r.imported.map { it.name }, r.skipped.toString())
    }

    @Test
    fun uniqueNames() {
        val imp = ConfigImporter(listOf("A", "a (2)"))
        assertEquals("A (3)", imp.uniqueName("A"))
        assertEquals("B", imp.uniqueName("B"))
        assertEquals("b (2)", imp.uniqueName("b"))
        assertEquals("Config", imp.uniqueName("   "))
    }

    @Test
    fun severalConfigsInOneText() {
        val text = "# Germany\n${TestData.plainWg}\n\n# Name = France 1\n${TestData.awg10}\n${TestData.plainWg}"
        val r = ConfigImporter().importText(text, "Config", "subscription")
        assertEquals(emptyList(), r.skipped)
        assertEquals(listOf("Germany", "France 1", "Config"), r.imported.map { it.name })
        assertEquals(listOf(Protocol.WIREGUARD, Protocol.AMNEZIAWG, Protocol.WIREGUARD), r.imported.map { it.protocol })
        assertTrue(r.imported.all { Regex("(?i)\\[interface]").findAll(it.text).count() == 1 })
        // One broken config does not take the others with it.
        val broken = ConfigImporter().importText(text + "\n[Interface]\nPrivateKey = nonsense\n", "Config", "subscription")
        assertEquals(3, broken.imported.size)
        assertEquals(1, broken.skipped.size)
    }
}
