package io.github.rgoogoonani.wgclient.core.config.ovpn

import io.github.rgoogoonani.wgclient.core.config.ConfigException
import io.github.rgoogoonani.wgclient.core.config.ConfigIssue
import io.github.rgoogoonani.wgclient.core.config.ConfigIssue.Code
import io.github.rgoogoonani.wgclient.core.config.ConfigIssue.Severity
import java.util.Base64

data class OvpnRemote(val host: String, val port: Int, val proto: String)

/**
 * A validated, self-contained OpenVPN client profile: every referenced file
 * is inlined, options that cannot work on Android are removed and embedded
 * credentials are extracted so they can be supplied over the management
 * interface instead of being written to disk.
 */
data class OvpnProfile(
    /** Sanitized config text (without runtime/management additions). */
    val text: String,
    val remotes: List<OvpnRemote>,
    val needsUserPass: Boolean,
    val needsPrivateKeyPassword: Boolean,
    val embeddedUsername: String?,
    val embeddedPassword: String?,
    val issues: List<ConfigIssue>,
) {
    val warnings: List<ConfigIssue> get() = issues.filter { !it.isError }

    companion object {
        /** Options that reference a file which we inline. */
        private val FILE_OPTIONS = setOf(
            "ca", "cert", "key", "tls-auth", "tls-crypt", "tls-crypt-v2", "pkcs12",
            "extra-certs", "crl-verify", "http-proxy-user-pass", "peer-fingerprint",
        )
        private val BINARY_FILE_OPTIONS = setOf("pkcs12")

        /** Options that cannot or must not run inside the Android app. */
        private val REMOVED_OPTIONS = setOf(
            "up", "down", "route-up", "route-pre-down", "ipchange", "tls-verify", "learn-address",
            "client-connect", "client-disconnect", "auth-user-pass-verify", "plugin", "daemon",
            "log", "log-append", "syslog", "writepid", "status", "status-version", "user", "group",
            "chroot", "cd", "dev-node", "script-security", "iproute", "route-method", "ip-win32",
            "tap-sleep", "dhcp-renew", "dhcp-release", "dhcp-pre-release", "register-dns",
            "block-outside-dns", "service", "windows-driver", "show-net-up", "allow-nonadmin",
            "msg-channel", "dns-updown", "mlock", "cryptoapicert", "machine-readable-output",
            "config", "win-sys", "askpass", "auth-retry", "management", "management-client",
            "management-hold", "management-query-passwords", "management-query-proxy",
            "management-query-remote", "management-signal", "management-forget-disconnect",
            "management-up-down", "management-client-auth", "management-client-user",
            "management-client-group", "management-log-cache", "management-external-key",
            "management-external-cert", "route-delay", "nice", "ifconfig-noexec", "route-noexec",
        )

        private val LEGACY_CIPHERS = listOf("BF-", "CAST5-", "DES-", "DESX", "RC2-", "SEED-", "IDEA-")

        /**
         * @param resolveFile returns the bytes of a file referenced by the
         *   profile (e.g. from the same folder of an imported zip), or null.
         */
        fun build(text: String, resolveFile: (String) -> ByteArray? = { null }): OvpnProfile {
            val parsed = OvpnParser.parse(text)
            val issues = ArrayList(parsed.issues)
            fun err(code: Code, line: Int? = null, key: String? = null, detail: String? = null) {
                issues += ConfigIssue(Severity.ERROR, code, line, key, detail)
            }
            fun warn(code: Code, line: Int? = null, key: String? = null, detail: String? = null) {
                issues += ConfigIssue(Severity.WARNING, code, line, key, detail)
            }

            val doc = parsed.document
            if (doc.items.isEmpty()) {
                err(Code.EMPTY)
                throw ConfigException(issues)
            }
            if (doc.has("server") || doc.has("tls-server") || doc.first("mode")?.args?.firstOrNull() == "server") {
                err(Code.OVPN_NOT_CLIENT)
            }
            if (doc.has("secret")) err(Code.OVPN_STATIC_KEY_UNSUPPORTED)
            val dev = doc.first("dev")?.args?.firstOrNull()?.lowercase()
            val devType = doc.first("dev-type")?.args?.firstOrNull()?.lowercase()
            if (dev?.startsWith("tap") == true || devType == "tap") err(Code.OVPN_TAP_UNSUPPORTED, doc.first("dev")?.line)

            val out = StringBuilder()
            var username: String? = null
            var password: String? = null
            var needsUserPass = false
            var keyDirectionWritten = doc.has("key-direction")
            val legacyCipher = doc.all("cipher").plus(doc.all("data-ciphers-fallback"))
                .flatMap { it.args }.any { c -> LEGACY_CIPHERS.any { c.uppercase().startsWith(it) } }
            var hasClient = doc.has("client") || doc.has("tls-client")

            fun appendDirective(name: String, args: List<String>) {
                out.append(name)
                for (a in args) out.append(' ').append(OvpnParser.quote(a))
                out.append('\n')
            }
            fun appendBlock(tag: String, content: String) {
                out.append('<').append(tag).append(">\n")
                out.append(content.trimEnd('\n', '\r')).append('\n')
                out.append("</").append(tag).append(">\n")
            }

            for (item in doc.items) {
                when (item) {
                    is OvpnBlock -> when (item.tag) {
                        "auth-user-pass" -> {
                            val l = item.content.lines().map { it.trim() }.filter { it.isNotEmpty() }
                            username = l.getOrNull(0); password = l.getOrNull(1)
                            needsUserPass = true
                        }
                        else -> appendBlock(item.tag, item.content)
                    }
                    is OvpnDirective -> {
                        val name = item.name
                        when {
                            name in REMOVED_OPTIONS -> warn(Code.OVPN_REMOVED_OPTION, item.line, name)
                            name == "verb" -> {
                                val v = item.args.firstOrNull()?.toIntOrNull() ?: 3
                                appendDirective("verb", listOf(v.coerceIn(1, 4).toString()))
                            }
                            name == "auth-user-pass" -> {
                                needsUserPass = true
                                val file = item.args.firstOrNull()
                                if (file != null && file != "[inline]") {
                                    val bytes = resolveFile(file)
                                    if (bytes != null) {
                                        val l = String(bytes, Charsets.UTF_8).lines().map { it.trim() }.filter { it.isNotEmpty() }
                                        username = l.getOrNull(0); password = l.getOrNull(1)
                                    }
                                }
                            }
                            name in FILE_OPTIONS && item.args.isNotEmpty() && item.args[0] != "[inline]" -> {
                                val file = item.args[0]
                                if (name == "crl-verify" && item.args.getOrNull(1) == "dir") {
                                    warn(Code.OVPN_REMOVED_OPTION, item.line, name, "directory")
                                } else if (name == "peer-fingerprint") {
                                    // Single fingerprint on the line, not a file.
                                    appendDirective(name, item.args)
                                } else {
                                    val bytes = resolveFile(file)
                                    if (bytes == null) {
                                        err(Code.OVPN_MISSING_FILE, item.line, name, file)
                                    } else {
                                        val content = if (name in BINARY_FILE_OPTIONS) {
                                            Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(bytes)
                                        } else String(bytes, Charsets.UTF_8).replace("\r\n", "\n")
                                        appendBlock(name, content)
                                        if (name == "tls-auth") {
                                            val dir = item.args.getOrNull(1)
                                            if (dir != null && !keyDirectionWritten) {
                                                appendDirective("key-direction", listOf(dir))
                                                keyDirectionWritten = true
                                            }
                                        }
                                    }
                                }
                            }
                            name == "http-proxy" && item.args.size >= 3 && item.args[2] !in setOf("auto", "auto-nct", "stdin", "[inline]") -> {
                                val bytes = resolveFile(item.args[2])
                                if (bytes == null) {
                                    err(Code.OVPN_MISSING_FILE, item.line, name, item.args[2])
                                } else {
                                    appendDirective(name, item.args.take(2) + "[inline]" + item.args.drop(3))
                                    appendBlock("http-proxy-user-pass", String(bytes, Charsets.UTF_8))
                                }
                            }
                            else -> appendDirective(name, item.args)
                        }
                    }
                }
            }
            if (needsUserPass) appendDirective("auth-user-pass", emptyList())
            if (!hasClient && issues.none { it.code == Code.OVPN_NOT_CLIENT || it.code == Code.OVPN_STATIC_KEY_UNSUPPORTED }) {
                appendDirective("client", emptyList())
                hasClient = true
            }
            if (dev == null) appendDirective("dev", listOf("tun"))
            if (!doc.has("verb")) appendDirective("verb", listOf("3"))
            if ((doc.has("comp-lzo") || doc.has("compress")) && !doc.has("allow-compression")) {
                // Old servers still push compression. Accept compressed packets
                // from them without compressing our own (VORACLE safe).
                appendDirective("allow-compression", listOf("asym"))
            }
            if (legacyCipher && !doc.has("providers")) appendDirective("providers", listOf("legacy", "default"))
            // Fail fast on wrong credentials instead of looping.
            appendDirective("auth-retry", listOf("none"))

            val remotes = collectRemotes(doc)
            if (remotes.isEmpty()) err(Code.OVPN_NO_REMOTE)

            val keyText = (doc.block("key")?.content ?: "") + (doc.block("pkcs12")?.content ?: "")
            val needsKeyPass = keyText.contains("ENCRYPTED") ||
                doc.has("askpass") ||
                (doc.first("key")?.args?.firstOrNull()?.let { f -> resolveFile(f)?.let { String(it).contains("ENCRYPTED") } } == true)

            if (issues.any { it.isError }) throw ConfigException(issues)
            return OvpnProfile(
                text = out.toString(),
                remotes = remotes,
                needsUserPass = needsUserPass,
                needsPrivateKeyPassword = needsKeyPass,
                embeddedUsername = username,
                embeddedPassword = password,
                issues = issues.toList(),
            )
        }

        private fun collectRemotes(doc: OvpnDocument): List<OvpnRemote> {
            fun fromDoc(d: OvpnDocument, defPort: Int, defProto: String): List<OvpnRemote> {
                val port = d.first("port")?.args?.firstOrNull()?.toIntOrNull()
                    ?: d.first("rport")?.args?.firstOrNull()?.toIntOrNull() ?: defPort
                val proto = d.first("proto")?.args?.firstOrNull()?.lowercase() ?: defProto
                return d.all("remote").mapNotNull { r ->
                    val host = r.args.getOrNull(0) ?: return@mapNotNull null
                    OvpnRemote(
                        host = host,
                        port = r.args.getOrNull(1)?.toIntOrNull() ?: port,
                        proto = normalizeProto(r.args.getOrNull(2)?.lowercase() ?: proto),
                    )
                }
            }
            val globalPort = doc.first("port")?.args?.firstOrNull()?.toIntOrNull()
                ?: doc.first("rport")?.args?.firstOrNull()?.toIntOrNull() ?: 1194
            val globalProto = doc.first("proto")?.args?.firstOrNull()?.lowercase() ?: "udp"
            val list = ArrayList(fromDoc(doc, globalPort, globalProto))
            for (b in doc.blocks.filter { it.tag == "connection" }) {
                list += fromDoc(OvpnParser.parse(b.content).document, globalPort, globalProto)
            }
            return list
        }

        private fun normalizeProto(p: String): String = when {
            p.startsWith("tcp") -> "tcp"
            else -> "udp"
        }
    }
}
