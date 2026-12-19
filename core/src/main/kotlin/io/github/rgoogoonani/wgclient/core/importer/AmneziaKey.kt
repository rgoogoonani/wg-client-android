package io.github.rgoogoonani.wgclient.core.importer

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.Inflater

/**
 * Decoder for AmneziaVPN connection keys (`vpn://...`).
 *
 * Format: base64url of Qt's qCompress() output (4 byte big endian length +
 * zlib stream) wrapping a JSON document. Older keys are plain base64 JSON.
 * The JSON lists "containers"; each protocol object carries the ready to use
 * client config inside `last_config` (itself a JSON string with a "config"
 * field).
 */
object AmneziaKey {

    data class Entry(val name: String, val config: String, val container: String)

    data class Result(val entries: List<Entry>, val unsupported: List<String>)

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val KEY_REGEX = Regex("vpn://[A-Za-z0-9_\\-+/=]+")

    fun findKeys(text: String): List<String> = KEY_REGEX.findAll(text).map { it.value }.toList()

    fun decodeToJson(key: String): String {
        val payload = key.trim().removePrefix("vpn://").trim()
        val bytes = decodeBase64(payload) ?: throw IllegalArgumentException("not base64")
        val unpacked = qUncompress(bytes) ?: bytes
        return String(unpacked, Charsets.UTF_8)
    }

    fun decode(key: String): Result {
        val root = json.parseToJsonElement(decodeToJson(key)) as? JsonObject
            ?: throw IllegalArgumentException("unexpected key content")
        val description = root.str("description")?.takeIf { it.isNotBlank() }
            ?: root.str("name")?.takeIf { it.isNotBlank() }
            ?: root.str("hostName")
            ?: "Amnezia"
        val dns1 = root.str("dns1")?.takeIf { it.isNotBlank() } ?: "1.1.1.1"
        val dns2 = root.str("dns2")?.takeIf { it.isNotBlank() } ?: "1.0.0.1"
        val host = root.str("hostName")

        val entries = ArrayList<Entry>()
        val unsupported = ArrayList<String>()
        val containers = root["containers"] as? JsonArray ?: JsonArray(emptyList())
        val defaultContainer = root.str("defaultContainer")
        // Default container first so it gets the plain name.
        val ordered = containers.mapNotNull { it as? JsonObject }
            .sortedBy { if (it.str("container") == defaultContainer) 0 else 1 }
        for (c in ordered) {
            val containerName = c.str("container") ?: "unknown"
            var found = false
            for ((protoKey, value) in c) {
                val proto = value as? JsonObject ?: continue
                val cfg = extractConfig(proto, host) ?: continue
                val text = substitute(cfg, dns1, dns2)
                if (looksSupported(text)) {
                    entries += Entry(description, text, containerName)
                    found = true
                } else if (protoKey != "container") {
                    unsupported += containerName
                }
            }
            if (!found && containerName !in unsupported) unsupported += containerName
        }
        // Keys made by "share connection" for a single protocol sometimes put
        // the config at the top level.
        if (entries.isEmpty()) {
            extractConfig(root, host)?.let { cfg ->
                val text = substitute(cfg, dns1, dns2)
                if (looksSupported(text)) entries += Entry(description, text, "native")
            }
        }
        // Several containers -> distinguish names by protocol.
        val named = if (entries.size > 1) entries.mapIndexed { i, e ->
            if (i == 0) e else e.copy(name = "${e.name} · ${protocolLabel(e.container)}")
        } else entries
        return Result(named, unsupported.distinct().filter { u -> named.none { it.container == u } })
    }

    private fun protocolLabel(container: String): String = when {
        container.contains("awg") -> "AWG"
        container.contains("wireguard") -> "WireGuard"
        container.contains("openvpn") -> "OpenVPN"
        else -> container.removePrefix("amnezia-")
    }

    private fun looksSupported(text: String): Boolean =
        text.contains("[Interface]", ignoreCase = true) ||
            Regex("(?im)^\\s*(client|remote\\s)").containsMatchIn(text)

    private fun extractConfig(obj: JsonObject, host: String?): String? {
        // 1) last_config: JSON string with a "config" field.
        obj.str("last_config")?.let { lc ->
            val inner = runCatching { json.parseToJsonElement(lc) as? JsonObject }.getOrNull()
            inner?.str("config")?.let { return it }
            inner?.let { buildWgFromFields(it, host) }?.let { return it }
        }
        // 2) direct "config" string.
        obj.str("config")?.takeIf { it.contains("[Interface]", true) || it.contains("remote ") }?.let { return it }
        return null
    }

    /** Builds a wg-quick config from Amnezia's separate fields when "config" is missing. */
    private fun buildWgFromFields(o: JsonObject, host: String?): String? {
        val priv = o.str("client_priv_key") ?: return null
        val ip = o.str("client_ip") ?: return null
        val pub = o.str("server_pub_key") ?: return null
        val h = o.str("hostName") ?: host ?: return null
        val port = o.str("port") ?: return null
        val sb = StringBuilder("[Interface]\n")
        sb.append("PrivateKey = ").append(priv).append('\n')
        sb.append("Address = ").append(if (ip.contains('/')) ip else "$ip/32").append('\n')
        sb.append("DNS = \$PRIMARY_DNS, \$SECONDARY_DNS\n")
        o.str("mtu")?.let { sb.append("MTU = ").append(it).append('\n') }
        for (k in listOf("Jc", "Jmin", "Jmax", "S1", "S2", "S3", "S4", "H1", "H2", "H3", "H4", "I1", "I2", "I3", "I4", "I5")) {
            o.str(k)?.takeIf { it.isNotBlank() }?.let { sb.append(k).append(" = ").append(it).append('\n') }
        }
        sb.append("\n[Peer]\nPublicKey = ").append(pub).append('\n')
        o.str("psk_key")?.takeIf { it.isNotBlank() }?.let { sb.append("PresharedKey = ").append(it).append('\n') }
        sb.append("AllowedIPs = ").append(o.str("allowed_ips") ?: "0.0.0.0/0, ::/0").append('\n')
        sb.append("Endpoint = ").append(h).append(':').append(port).append('\n')
        sb.append("PersistentKeepalive = ").append(o.str("persistent_keep_alive") ?: "25").append('\n')
        return sb.toString()
    }

    private fun substitute(cfg: String, dns1: String, dns2: String): String =
        cfg.replace("\$PRIMARY_DNS", dns1).replace("\$SECONDARY_DNS", dns2)
            .replace("\r\n", "\n")

    private fun JsonObject.str(key: String): String? = when (val v: JsonElement? = this[key]) {
        is JsonPrimitive -> v.contentOrNull
        else -> null
    }

    private fun decodeBase64(s: String): ByteArray? {
        val clean = s.filterNot { it.isWhitespace() }
        val std = clean.replace('-', '+').replace('_', '/')
        val padded = std + "=".repeat((4 - std.length % 4) % 4)
        return try {
            Base64.getDecoder().decode(padded)
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    /** Qt qUncompress: 4 byte big endian size followed by a zlib stream. */
    private fun qUncompress(data: ByteArray): ByteArray? {
        if (data.size < 6) return null
        val expected = ((data[0].toLong() and 0xff) shl 24) or ((data[1].toLong() and 0xff) shl 16) or
            ((data[2].toLong() and 0xff) shl 8) or (data[3].toLong() and 0xff)
        if (expected <= 0 || expected > 16L * 1024 * 1024) return null
        val inflater = Inflater()
        return try {
            inflater.setInput(data, 4, data.size - 4)
            val out = ByteArrayOutputStream(expected.toInt())
            val buf = ByteArray(8192)
            while (!inflater.finished()) {
                val n = inflater.inflate(buf)
                if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) break
                out.write(buf, 0, n)
                if (out.size() > expected) return null
            }
            if (!inflater.finished()) null else out.toByteArray()
        } catch (_: Exception) {
            null
        } finally {
            inflater.end()
        }
    }

    /** Encodes JSON the way Amnezia does (used for export and tests). */
    fun encode(jsonText: String): String {
        val raw = jsonText.toByteArray(Charsets.UTF_8)
        val deflater = java.util.zip.Deflater(8)
        deflater.setInput(raw)
        deflater.finish()
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf((raw.size ushr 24).toByte(), (raw.size ushr 16).toByte(), (raw.size ushr 8).toByte(), raw.size.toByte()))
        val buf = ByteArray(8192)
        while (!deflater.finished()) out.write(buf, 0, deflater.deflate(buf))
        deflater.end()
        return "vpn://" + Base64.getUrlEncoder().withoutPadding().encodeToString(out.toByteArray())
    }
}
