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
    /** Behind an HTTP/SOCKS proxy the proxy looks up the server's name. */
    val usesProxy: Boolean = false,
    val hasConnectTimeout: Boolean = false,
) {
    val warnings: List<ConfigIssue> get() = issues.filter { !it.isError }

    companion object {
        /** Options that reference a file which we inline. */
        private val FILE_OPTIONS = setOf(
            "ca", "cert", "key", "tls-auth", "tls-crypt", "tls-crypt-v2", "pkcs12",
            "extra-certs", "crl-verify",
        )
        private val BINARY_FILE_OPTIONS = setOf("pkcs12")

        /**
         * The client options passed on to OpenVPN. Configs come from strangers,
         * and OpenVPN can run programs, load libraries and read or write any
         * file of the app, so everything not on this list is dropped.
         */
        private val ALLOWED_OPTIONS = setOf(
            // connection
            "client", "tls-client", "pull", "dev", "dev-type", "proto", "proto-force", "remote", "remote-random",
            "remote-random-hostname", "port", "rport", "lport", "local", "nobind", "bind", "float", "resolv-retry",
            "connect-retry", "connect-retry-max", "connect-timeout", "server-poll-timeout", "explicit-exit-notify",
            "keepalive", "ping", "ping-exit", "ping-restart", "ping-timer-rem", "inactive", "session-timeout",
            "persist-key", "persist-tun", "persist-local-ip", "persist-remote-ip", "http-proxy", "http-proxy-option",
            "http-proxy-timeout", "socks-proxy",
            // packets
            "tun-mtu", "tun-mtu-extra", "tun-mtu-max", "link-mtu", "max-packet-size", "fragment", "mssfix", "mtu-disc",
            "sndbuf", "rcvbuf", "txqueuelen", "tcp-nodelay", "tcp-queue-limit", "shaper", "fast-io", "passtos",
            "comp-lzo", "comp-noadapt", "compress", "allow-compression",
            // keys and ciphers
            "ca", "cert", "key", "pkcs12", "extra-certs", "crl-verify", "tls-auth", "tls-crypt", "tls-crypt-v2",
            "key-direction", "peer-fingerprint", "verify-hash", "remote-cert-tls", "remote-cert-ku", "remote-cert-eku",
            "ns-cert-type", "verify-x509-name", "x509-username-field", "auth", "cipher", "ncp-ciphers", "ncp-disable",
            "data-ciphers", "data-ciphers-fallback", "keysize", "key-method", "tls-cipher", "tls-ciphersuites",
            "tls-cert-profile", "tls-groups", "ecdh-curve", "tls-version-min", "tls-version-max", "tls-timeout",
            "tls-exit", "hand-window", "tran-window", "reneg-sec", "reneg-bytes", "reneg-pkts", "single-session",
            "replay-window", "no-replay", "mute-replay-warnings", "keying-material-exporter",
            "force-tls-key-material-export", "providers", "compat-mode",
            // sign-in
            "auth-user-pass", "auth-nocache", "auth-token", "auth-token-user", "static-challenge", "push-peer-info",
            // addresses, routes, DNS
            "route", "route-ipv6", "route-gateway", "route-ipv6-gateway", "route-metric", "route-nopull", "max-routes",
            "redirect-gateway", "redirect-private", "allow-pull-fqdn", "pull-filter", "ifconfig", "ifconfig-ipv6",
            "ifconfig-nowarn", "topology", "dhcp-option", "dns", "block-ipv6", "client-nat",
            // the rest
            "setenv", "setenv-safe", "verb", "mute", "disable-occ", "disable-dco", "opt-verify", "allow-recursive-routing",
        )

        private val ALLOWED_BLOCKS = setOf(
            "ca", "cert", "key", "pkcs12", "extra-certs", "crl-verify", "tls-auth", "tls-crypt", "tls-crypt-v2",
            "peer-fingerprint", "http-proxy-user-pass", "auth-user-pass", "connection",
        )

        /** Set by this app itself; dropped without telling the user. */
        private val OWN_OPTIONS = setOf("auth-retry", "ignore-unknown-option", "mode")

        private val LEGACY_CIPHERS = listOf("BF-", "CAST5-", "DES-", "DESX", "RC2-", "SEED-", "IDEA-")

        /** What OpenVPN 2.7 offers when a config has no data-ciphers. */
        private const val DEFAULT_DATA_CIPHERS = "AES-256-GCM:AES-128-GCM:CHACHA20-POLY1305"

        /**
         * @param resolveFile returns the bytes of a file referenced by the
         *   profile (e.g. from the same folder of an imported zip), or null.
         */
        fun build(text: String, resolveFile: (String) -> ByteArray? = { null }): OvpnProfile {
            val parsed = OvpnParser.parse(text)
            val w = Writer(parsed, resolveFile)
            val doc = parsed.document
            if (doc.items.isEmpty()) {
                w.err(Code.EMPTY)
                throw ConfigException(w.issues)
            }
            if (doc.has("server") || doc.has("tls-server") || doc.first("mode")?.args?.firstOrNull() == "server") {
                w.err(Code.OVPN_NOT_CLIENT)
            }
            if (doc.has("secret")) w.err(Code.OVPN_STATIC_KEY_UNSUPPORTED)
            val dev = doc.first("dev")?.args?.firstOrNull()?.lowercase()
            val devType = doc.first("dev-type")?.args?.firstOrNull()?.lowercase()
            if (dev?.startsWith("tap") == true || devType == "tap") w.err(Code.OVPN_TAP_UNSUPPORTED, doc.first("dev")?.line)

            w.write(doc)
            if (w.needsUserPass) w.option("auth-user-pass")
            val hasClient = doc.has("client") || doc.has("tls-client")
            if (!hasClient && w.issues.none { it.code == Code.OVPN_NOT_CLIENT || it.code == Code.OVPN_STATIC_KEY_UNSUPPORTED }) {
                w.option("client")
            }
            if (dev == null) w.option("dev", "tun")
            if (!doc.has("verb")) w.option("verb", "3")
            if ((doc.has("comp-lzo") || doc.has("compress")) && !doc.has("allow-compression")) {
                // Old servers still push compression. Accept compressed packets
                // from them without compressing our own (VORACLE safe).
                w.option("allow-compression", "asym")
            }
            val legacyCipher = doc.all("cipher").plus(doc.all("data-ciphers-fallback"))
                .flatMap { it.args }.any { c -> LEGACY_CIPHERS.any { c.uppercase().startsWith(it) } }
            if (legacyCipher && !doc.has("providers")) w.option("providers", "legacy", "default")
            // Since OpenVPN 2.6 "cipher" alone is ignored: older servers (MikroTik, OpenVPN before 2.4)
            // use that one and nothing else, so it has to be offered as well.
            val cipher = doc.first("cipher")?.args?.firstOrNull()?.takeIf { !it.equals("none", ignoreCase = true) }
            if (cipher != null) {
                val offered = (doc.all("data-ciphers") + doc.all("ncp-ciphers")).lastOrNull()?.args?.firstOrNull() ?: DEFAULT_DATA_CIPHERS
                if (offered.split(':').none { it.trimStart('?').equals(cipher, ignoreCase = true) }) w.option("data-ciphers", "$offered:$cipher")
                if (!doc.has("data-ciphers-fallback")) w.option("data-ciphers-fallback", cipher)
            }
            // Fail fast on wrong credentials instead of looping.
            w.option("auth-retry", "none")

            val remotes = collectRemotes(doc)
            if (remotes.isEmpty()) w.err(Code.OVPN_NO_REMOTE)

            val keyText = (doc.block("key")?.content ?: "") + (doc.block("pkcs12")?.content ?: "")
            val needsKeyPass = keyText.contains("ENCRYPTED") ||
                doc.has("askpass") ||
                (doc.first("key")?.args?.firstOrNull()?.let { f -> resolveFile(f)?.let { String(it).contains("ENCRYPTED") } } == true)

            if (w.issues.any { it.isError }) throw ConfigException(w.issues)
            return OvpnProfile(
                text = w.out.toString(),
                remotes = remotes,
                needsUserPass = w.needsUserPass,
                needsPrivateKeyPassword = needsKeyPass,
                embeddedUsername = w.username,
                embeddedPassword = w.password,
                issues = w.issues.toList(),
                usesProxy = scopes(doc).any { it.has("http-proxy") || it.has("socks-proxy") },
                hasConnectTimeout = scopes(doc).any { it.has("connect-timeout") || it.has("server-poll-timeout") },
            )
        }

        /**
         * Writes the config again from what was understood, so OpenVPN never
         * sees a line that this parser read differently.
         */
        private class Writer(parsed: OvpnParser.Result, private val resolveFile: (String) -> ByteArray?) {
            val issues = ArrayList(parsed.issues)
            val out = StringBuilder()
            var username: String? = null
            var password: String? = null
            var needsUserPass = false
            private var keyDirection = parsed.document.has("key-direction")

            fun err(code: Code, line: Int? = null, key: String? = null, detail: String? = null) {
                issues += ConfigIssue(Severity.ERROR, code, line, key, detail)
            }

            private fun dropped(name: String, line: Int, detail: String? = null) {
                issues += ConfigIssue(Severity.WARNING, Code.OVPN_REMOVED_OPTION, line, name.take(40), detail)
            }

            fun option(name: String, vararg args: String) = option(name, args.toList())

            private fun option(name: String, args: List<String>) {
                out.append(name)
                for (a in args) out.append(' ').append(OvpnParser.quote(a))
                out.append('\n')
            }

            private fun credentials(text: String) {
                val l = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
                username = l.getOrNull(0)
                password = l.getOrNull(1)
            }

            private fun keyDirection(args: List<String>) {
                val dir = args.getOrNull(1) ?: return
                if (!keyDirection) option("key-direction", dir)
                keyDirection = true
            }

            fun write(doc: OvpnDocument, firstLine: Int = 0) {
                for (item in doc.items) when (item) {
                    is OvpnBlock -> block(item.tag, item.content, firstLine + item.line)
                    is OvpnDirective -> directive(item.name, item.args, firstLine + item.line)
                }
            }

            private fun block(tag: String, content: String, line: Int) {
                when {
                    tag !in ALLOWED_BLOCKS -> dropped("<$tag>", line)
                    tag == "auth-user-pass" -> {
                        credentials(content)
                        needsUserPass = true
                    }
                    tag == "connection" -> {
                        val inner = OvpnParser.parse(content)
                        issues += inner.issues.map { it.copy(line = (it.line ?: 0) + line) }
                        if (inner.document.has("connection")) return dropped("<$tag>", line)
                        out.append("<connection>\n")
                        write(inner.document, line)
                        out.append("</connection>\n")
                    }
                    // OpenVPN reads long lines in pieces and could end the block here.
                    content.contains("</$tag", ignoreCase = true) -> err(Code.MALFORMED_LINE, line, tag)
                    else -> {
                        out.append('<').append(tag).append(">\n")
                        out.append(content.trimEnd('\n', '\r')).append('\n')
                        out.append("</").append(tag).append(">\n")
                    }
                }
            }

            private fun directive(name: String, args: List<String>, line: Int) {
                val first = args.firstOrNull()
                when {
                    name in OWN_OPTIONS -> Unit
                    name !in ALLOWED_OPTIONS -> dropped(name, line)
                    name == "verb" -> option("verb", (first?.toIntOrNull() ?: 3).coerceIn(1, 4).toString())
                    // "setenv opt X" is option X for clients that know it.
                    name == "setenv" && first == "opt" -> {
                        val opt = args.getOrNull(1)?.removePrefix("--")?.lowercase()
                        if (opt != null && opt != "setenv") directive(opt, args.drop(2), line)
                    }
                    // Variables only matter to scripts, which never run here, except those sent to the server.
                    name == "setenv" || name == "setenv-safe" ->
                        if (first != null && (first.startsWith("UV_") || first.startsWith("IV_"))) option(name, args)
                    name == "providers" -> args.filter { it == "legacy" || it == "default" }.let { if (it.isNotEmpty()) option(name, it) }
                    name == "socks-proxy" -> {
                        // OpenVPN sends the content of the file in the third argument to the proxy.
                        if (args.size > 2) dropped(name, line, args[2])
                        option(name, args.take(2))
                    }
                    name == "auth-user-pass" -> {
                        needsUserPass = true
                        if (first != null && first != "[inline]") resolveFile(first)?.let { credentials(String(it, Charsets.UTF_8)) }
                    }
                    name in FILE_OPTIONS -> file(name, args, line)
                    name == "http-proxy" && args.size >= 3 && args[2] !in setOf("auto", "auto-nct", "stdin", "[inline]") -> {
                        val bytes = resolveFile(args[2]) ?: return err(Code.OVPN_MISSING_FILE, line, name, args[2])
                        option(name, args.take(2) + "[inline]" + args.drop(3))
                        block("http-proxy-user-pass", String(bytes, Charsets.UTF_8), line)
                    }
                    else -> option(name, args)
                }
            }

            /** An option that names a file: the file goes into the config. */
            private fun file(name: String, args: List<String>, line: Int) {
                val file = args.firstOrNull()
                // "tls-auth [inline] 1" announces the block that follows; the block is enough.
                if (file == null || file == "[inline]") {
                    if (name == "tls-auth") keyDirection(args)
                    return
                }
                if (name == "crl-verify" && args.getOrNull(1) == "dir") return dropped(name, line, "directory")
                val bytes = resolveFile(file) ?: return err(Code.OVPN_MISSING_FILE, line, name, file)
                val content = if (name in BINARY_FILE_OPTIONS) {
                    Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(bytes)
                } else String(bytes, Charsets.UTF_8).replace("\r\n", "\n")
                block(name, content, line)
                if (name == "tls-auth") keyDirection(args)
            }
        }

        /** The document and its `<connection>` blocks. */
        private fun scopes(doc: OvpnDocument): List<OvpnDocument> =
            listOf(doc) + doc.blocks.filter { it.tag == "connection" }.map { OvpnParser.parse(it.content).document }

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
