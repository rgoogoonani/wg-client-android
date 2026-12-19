package io.github.rgoogoonani.wgclient.core.config.wg

import io.github.rgoogoonani.wgclient.core.config.ConfigException
import io.github.rgoogoonani.wgclient.core.config.ConfigIssue
import io.github.rgoogoonani.wgclient.core.config.ConfigIssue.Code
import io.github.rgoogoonani.wgclient.core.config.ConfigIssue.Severity
import io.github.rgoogoonani.wgclient.core.net.IpAddress
import io.github.rgoogoonani.wgclient.core.net.IpNetwork

/**
 * Parser for wg-quick style configs ([Interface]/[Peer]) including every
 * AmneziaWG extension up to 3.1. It is lenient where real-world configs are
 * sloppy (case, spacing, BOM, CRLF, repeated keys) and strict where a mistake
 * would only show up later as a silent connection failure.
 */
object WgParser {

    data class Result(val config: WgConfig?, val issues: List<ConfigIssue>) {
        val errors: List<ConfigIssue> get() = issues.filter { it.isError }
        val warnings: List<ConfigIssue> get() = issues.filter { !it.isError }
        fun getOrThrow(): WgConfig = config ?: throw ConfigException(issues)
    }

    private val IGNORED_INTERFACE_KEYS = setOf("table", "fwmark", "preup", "postup", "predown", "postdown", "saveconfig")

    /** Quick check used by importers to recognise the format. */
    fun looksLikeWg(text: String): Boolean {
        val t = text.removePrefix("\uFEFF")
        return Regex("(?im)^\\s*\\[interface]\\s*$").containsMatchIn(t) &&
            Regex("(?im)^\\s*privatekey\\s*=").containsMatchIn(t)
    }

    fun parse(text: String): Result {
        val issues = ArrayList<ConfigIssue>()
        fun err(code: Code, line: Int? = null, key: String? = null, detail: String? = null) {
            issues += ConfigIssue(Severity.ERROR, code, line, key, detail)
        }
        fun warn(code: Code, line: Int? = null, key: String? = null, detail: String? = null) {
            issues += ConfigIssue(Severity.WARNING, code, line, key, detail)
        }

        val body = text.removePrefix("\uFEFF")
        if (body.isBlank()) {
            err(Code.EMPTY)
            return Result(null, issues)
        }

        // Raw key/value pairs per section with line numbers.
        class Section(val name: String, val line: Int) {
            val entries = ArrayList<Triple<String, String, Int>>()
        }
        val sections = ArrayList<Section>()
        var current: Section? = null
        body.split('\n').forEachIndexed { idx, rawLine ->
            val lineNo = idx + 1
            var line = rawLine.trimEnd('\r')
            val hash = line.indexOf('#')
            if (hash >= 0) line = line.substring(0, hash)
            line = line.trim()
            if (line.isEmpty() || line.startsWith(";")) return@forEachIndexed
            if (line.startsWith("[") && line.endsWith("]")) {
                val name = line.substring(1, line.length - 1).trim().lowercase()
                if (name != "interface" && name != "peer") {
                    err(Code.UNKNOWN_SECTION, lineNo, detail = line)
                    current = null
                    return@forEachIndexed
                }
                current = Section(name, lineNo).also { sections += it }
                return@forEachIndexed
            }
            val eq = line.indexOf('=')
            if (eq <= 0) {
                err(Code.MALFORMED_LINE, lineNo, detail = line.take(60))
                return@forEachIndexed
            }
            val sec = current
            if (sec == null) {
                err(Code.KEY_OUTSIDE_SECTION, lineNo, line.substring(0, eq).trim())
                return@forEachIndexed
            }
            sec.entries += Triple(line.substring(0, eq).trim(), line.substring(eq + 1).trim(), lineNo)
        }

        val ifaceSections = sections.filter { it.name == "interface" }
        if (ifaceSections.isEmpty()) {
            err(Code.NOT_A_CONFIG)
            return Result(null, issues)
        }
        if (ifaceSections.size > 1) err(Code.UNKNOWN_SECTION, ifaceSections[1].line, detail = "[Interface] appears twice")

        // ---- [Interface]
        var privateKey: WgKey? = null
        val addresses = ArrayList<IpNetwork>()
        val dns = ArrayList<IpAddress>()
        val search = ArrayList<String>()
        var mtu: Int? = null
        var listenPort: Int? = null
        val awg = LinkedHashMap<AwgParam, String>()
        val included = ArrayList<String>()
        val excluded = ArrayList<String>()

        for ((key, value, ln) in ifaceSections.first().entries) {
            when (val k = key.lowercase()) {
                "privatekey" -> privateKey = WgKey.parse(value).also {
                    if (it == null || it.isZero) err(Code.INVALID_KEY, ln, key)
                }
                "address" -> splitList(value).forEach { a ->
                    val n = IpNetwork.parse(a)
                    if (n == null) err(Code.INVALID_ADDRESS, ln, key, a) else addresses += n
                }
                "dns" -> splitList(value).forEach { d ->
                    val ip = IpAddress.parse(d)
                    when {
                        ip != null -> dns += ip
                        Endpoint.isValidHost(d) -> search += d
                        else -> err(Code.INVALID_DNS, ln, key, d)
                    }
                }
                "mtu" -> {
                    val m = value.toIntOrNull()
                    if (m == null || m !in 576..65535) err(Code.INVALID_MTU, ln, key, value) else mtu = m
                }
                "listenport" -> {
                    val p = value.toIntOrNull()
                    if (p == null || p !in 0..65535) err(Code.INVALID_PORT, ln, key, value) else listenPort = p
                }
                "includedapplications" -> included += splitList(value)
                "excludedapplications" -> excluded += splitList(value)
                in IGNORED_INTERFACE_KEYS -> warn(Code.IGNORED_KEY, ln, key)
                in AwgParam.REMOVED_KEYS -> warn(Code.DEPRECATED_KEY, ln, key)
                else -> {
                    val p = AwgParam.fromConfName(k)
                    if (p == null) {
                        warn(Code.UNKNOWN_KEY, ln, key)
                    } else {
                        val norm = normalizeAwg(p, value, ln, key, issues)
                        if (norm != null) awg[p] = norm
                    }
                }
            }
        }
        if (privateKey == null && issues.none { it.code == Code.INVALID_KEY && it.key.equals("privatekey", true) }) {
            err(Code.MISSING_PRIVATE_KEY)
        }
        if (addresses.isEmpty() && issues.none { it.code == Code.INVALID_ADDRESS }) err(Code.MISSING_ADDRESS)
        if (mtu != null && mtu < 1280 && addresses.any { it.address.isV6 }) {
            warn(Code.INVALID_MTU, key = "MTU", detail = "IPv6 needs at least 1280")
        }
        validateAwgCombination(awg, issues)

        // ---- [Peer]
        val peers = ArrayList<WgPeer>()
        for (sec in sections.filter { it.name == "peer" }) {
            var pub: WgKey? = null
            var psk: WgKey? = null
            var endpoint: Endpoint? = null
            val allowed = ArrayList<IpNetwork>()
            var keepalive: String? = null
            var allowedSeen = false
            for ((key, value, ln) in sec.entries) {
                when (key.lowercase()) {
                    "publickey" -> pub = WgKey.parse(value).also { if (it == null) err(Code.INVALID_KEY, ln, key) }
                    "presharedkey" -> psk = WgKey.parse(value).also { if (it == null) err(Code.INVALID_KEY, ln, key) }
                    "endpoint" -> endpoint = Endpoint.parse(value).also { if (it == null) err(Code.INVALID_ENDPOINT, ln, key, value) }
                    "allowedips" -> {
                        allowedSeen = true
                        splitList(value).forEach { a ->
                            val n = IpNetwork.parse(a)
                            if (n == null) err(Code.INVALID_ALLOWED_IPS, ln, key, a) else allowed += n.canonical()
                        }
                    }
                    "persistentkeepalive" -> {
                        val v = value.replace(" ", "").lowercase()
                        if (v == "off" || v == "0" || v.isEmpty()) {
                            keepalive = null
                        } else {
                            val r = parseRange(v, 65535L)
                            if (r == null) err(Code.INVALID_NUMBER, ln, key, value) else keepalive = r
                        }
                    }
                    else -> warn(Code.UNKNOWN_KEY, ln, key)
                }
            }
            if (pub == null) {
                if (issues.none { it.line != null && it.line >= sec.line && it.code == Code.INVALID_KEY }) {
                    err(Code.MISSING_PUBLIC_KEY, sec.line)
                }
                continue
            }
            if (!allowedSeen || allowed.isEmpty()) warn(Code.NO_ALLOWED_IPS, sec.line)
            if (peers.any { it.publicKey == pub }) err(Code.DUPLICATE_PEER, sec.line)
            peers += WgPeer(pub, psk?.takeUnless { it.isZero }, endpoint, allowed.distinct(), keepalive)
        }
        if (sections.none { it.name == "peer" }) err(Code.NO_PEERS)
        else if (peers.isNotEmpty() && peers.none { it.endpoint != null }) err(Code.MISSING_ENDPOINT)

        if (issues.any { it.isError }) return Result(null, issues)
        val iface = WgInterface(
            privateKey = privateKey!!,
            addresses = addresses.distinct(),
            dnsServers = dns.distinct(),
            dnsSearchDomains = search.distinct(),
            mtu = mtu,
            listenPort = listenPort,
            awg = awg,
            includedApplications = included.distinct(),
            excludedApplications = excluded.distinct(),
        )
        val warnings = issues.toList()
        return Result(WgConfig(iface, peers, warnings), warnings)
    }

    private fun splitList(value: String): List<String> =
        value.split(',', ' ', '\t').map { it.trim() }.filter { it.isNotEmpty() }

    /** "a" or "a-b" with both ends <= [max]; returns the normalized text or null. */
    internal fun parseRange(text: String, max: Long): String? {
        val s = text.replace(" ", "")
        val parts = s.split('-')
        if (parts.size !in 1..2) return null
        val nums = parts.map { p -> if (p.isEmpty() || p.length > 10 || !p.all(Char::isDigit)) return null else p.toLong() }
        if (nums.any { it > max }) return null
        if (nums.size == 2 && nums[0] > nums[1]) return null
        return if (nums.size == 1 || nums[0] == nums[1]) nums[0].toString() else "${nums[0]}-${nums[1]}"
    }

    private fun normalizeAwg(p: AwgParam, raw: String, ln: Int, key: String, issues: MutableList<ConfigIssue>): String? {
        val v = raw.trim()
        fun err(code: Code, detail: String? = v) { issues += ConfigIssue(Severity.ERROR, code, ln, key, detail) }
        fun warn(code: Code, detail: String?) { issues += ConfigIssue(Severity.WARNING, code, ln, key, detail) }
        return when (p.type) {
            AwgParam.Type.UINT32, AwgParam.Type.UINT16 -> {
                val max = if (p.type == AwgParam.Type.UINT16) 65535L else 4294967295L
                val n = v.takeIf { it.isNotEmpty() && it.length <= 10 && it.all(Char::isDigit) }?.toLong()
                if (n == null || n > max) { err(Code.INVALID_NUMBER); null } else n.toString()
            }
            AwgParam.Type.RANGE32 -> {
                val lower = v.lowercase()
                if (lower.isEmpty() || lower == "off" || lower == "(off)") null
                else parseRange(lower, 4294967295L) ?: run { err(Code.INVALID_RANGE); null }
            }
            AwgParam.Type.BOOL -> when (v.lowercase()) {
                "true", "on", "yes", "1", "t" -> "true"
                "false", "off", "no", "0", "f" -> "false"
                else -> { err(Code.INVALID_BOOL); null }
            }
            AwgParam.Type.KEY -> {
                val k = WgKey.parse(v)
                if (k == null) { err(Code.INVALID_KEY, null); null } else if (k.isZero) null else k.toHex()
            }
            AwgParam.Type.TAGS -> normalizeTags(v, ::err, ::warn)
        }
    }

    /**
     * Validates an I1..I5 tag chain. Tags the engine does not know (e.g. the
     * old `<c>` counter) are dropped with a warning instead of breaking the
     * connection, since these packets are client-side only.
     */
    private fun normalizeTags(v: String, err: (Code, String?) -> Unit, warn: (Code, String?) -> Unit): String? {
        if (v.isEmpty()) return null
        val out = StringBuilder()
        var i = 0
        var any = false
        while (i < v.length) {
            val start = v.indexOf('<', i)
            if (start < 0) break
            val end = v.indexOf('>', start)
            if (end < 0) { err(Code.INVALID_TAGS, v.take(40)); return null }
            val tag = v.substring(start + 1, end).trim()
            val parts = tag.split(Regex("\\s+")).filter { it.isNotEmpty() }
            i = end + 1
            if (parts.isEmpty()) { err(Code.INVALID_TAGS, "<>"); return null }
            val name = parts[0].lowercase()
            if (name !in AwgParam.SUPPORTED_TAGS) {
                warn(Code.UNSUPPORTED_TAG, "<$tag>")
                continue
            }
            val arg = parts.getOrNull(1)
            val ok = when (name) {
                "b" -> arg != null && arg.startsWith("0x", true) && arg.length > 2 && (arg.length - 2) % 2 == 0 &&
                    arg.substring(2).all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }
                "r", "rc", "rd" -> arg != null && arg.all(Char::isDigit) && arg.length <= 4 && arg.toInt() <= 1000
                "t" -> arg == null
                else -> true
            }
            if (!ok) { err(Code.INVALID_TAGS, "<$tag>"); return null }
            out.append('<').append(name)
            if (arg != null) out.append(' ').append(arg)
            out.append('>')
            any = true
        }
        return if (any) out.toString() else null
    }

    private fun validateAwgCombination(awg: Map<AwgParam, String>, issues: MutableList<ConfigIssue>) {
        val jmin = awg[AwgParam.JMIN]?.toLongOrNull()
        val jmax = awg[AwgParam.JMAX]?.toLongOrNull()
        if (jmin != null && jmax != null && jmin > jmax) {
            issues += ConfigIssue(Severity.ERROR, Code.JUNK_MIN_GT_MAX, key = "Jmin", detail = "$jmin > $jmax")
        }
        if ((awg[AwgParam.JC]?.toLongOrNull() ?: 0) > 0 && jmax == null) {
            // Engine default for Jmax is 0 -> zero length junk; harmless but pointless.
            issues += ConfigIssue(Severity.WARNING, Code.INVALID_NUMBER, key = "Jmax", detail = "Jc set without Jmax")
        }
        // Unset headers keep the engine defaults 1..4 (plain WireGuard types),
        // so they take part in the overlap check exactly like the engine does.
        val headerParams = listOf(AwgParam.H1, AwgParam.H2, AwgParam.H3, AwgParam.H4)
        val headers = headerParams.mapIndexed { idx, p ->
            val v = awg[p] ?: (idx + 1).toString()
            val parts = v.split('-').map { it.toLong() }
            Triple(p, parts.first(), parts.last())
        }
        loop@ for (a in headers.indices) for (b in a + 1 until headers.size) {
            val x = headers[a]
            val y = headers[b]
            if (x.second <= y.third && y.second <= x.third) {
                issues += ConfigIssue(Severity.ERROR, Code.HEADERS_OVERLAP, key = x.first.confName, detail = "${x.first.confName}/${y.first.confName}")
                break@loop
            }
        }
        if (awg.containsKey(AwgParam.HEADER_PROTECTION_KEY)) {
            for (p in listOf(AwgParam.S1, AwgParam.S2, AwgParam.S3, AwgParam.S4)) {
                val s = awg[p]?.toLongOrNull() ?: 0
                if (s < 12) {
                    issues += ConfigIssue(Severity.ERROR, Code.HEADER_PROTECTION_NEEDS_PADDING, key = p.confName, detail = s.toString())
                    break
                }
            }
        }
    }
}
