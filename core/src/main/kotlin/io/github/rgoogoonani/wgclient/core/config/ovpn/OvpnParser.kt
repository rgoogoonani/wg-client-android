package io.github.rgoogoonani.wgclient.core.config.ovpn

import io.github.rgoogoonani.wgclient.core.config.ConfigIssue
import io.github.rgoogoonani.wgclient.core.config.ConfigIssue.Code
import io.github.rgoogoonani.wgclient.core.config.ConfigIssue.Severity

/** One option line, e.g. `remote vpn.example.com 1194 udp`. */
data class OvpnDirective(val name: String, val args: List<String>, val line: Int)

/** An inline block such as `<ca> ... </ca>` or `<connection> ... </connection>`. */
data class OvpnBlock(val tag: String, val content: String, val line: Int)

/** Order preserving representation of an .ovpn file. */
data class OvpnDocument(val items: List<Any>) {
    val directives: List<OvpnDirective> get() = items.filterIsInstance<OvpnDirective>()
    val blocks: List<OvpnBlock> get() = items.filterIsInstance<OvpnBlock>()
    fun first(name: String): OvpnDirective? = directives.firstOrNull { it.name == name }
    fun all(name: String): List<OvpnDirective> = directives.filter { it.name == name }
    fun block(tag: String): OvpnBlock? = blocks.firstOrNull { it.tag == tag }
    fun has(name: String): Boolean = directives.any { it.name == name } || blocks.any { it.tag == name }
}

/** Tokenizer/parser following OpenVPN's own `parse_line` rules. */
object OvpnParser {

    data class Result(val document: OvpnDocument, val issues: List<ConfigIssue>)

    fun looksLikeOvpn(text: String): Boolean {
        val t = text.removePrefix("\uFEFF")
        if (Regex("(?im)^\\s*\\[interface]").containsMatchIn(t)) return false
        val hasRemote = Regex("(?im)^\\s*(--)?remote\\s+\\S+").containsMatchIn(t)
        val hasClientish = Regex("(?im)^\\s*(--)?(client|tls-client|dev\\s+tun|dev\\s+tap|proto\\s+(udp|tcp)|<ca>|<connection>)").containsMatchIn(t)
        return hasClientish && (hasRemote || Regex("(?i)<connection>").containsMatchIn(t))
    }

    fun parse(text: String): Result {
        val issues = ArrayList<ConfigIssue>()
        val items = ArrayList<Any>()
        val lines = text.removePrefix("\uFEFF").split('\n').map { it.trimEnd('\r') }
        var i = 0
        while (i < lines.size) {
            val lineNo = i + 1
            val raw = lines[i]
            val trimmed = raw.trim()
            i++
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith(";")) continue
            val tokens = tokenize(raw) ?: run {
                issues += ConfigIssue(Severity.WARNING, Code.MALFORMED_LINE, lineNo, detail = trimmed.take(60))
                null
            } ?: continue
            if (tokens.isEmpty()) continue
            // Inline block: a line with nothing but "<tag>". Like OpenVPN, the
            // first line that begins with the closing tag ends it.
            val open = tokens.singleOrNull()?.let { Regex("<([A-Za-z0-9_-]+)>").matchEntire(it) }
            if (open != null) {
                val tag = open.groupValues[1].lowercase()
                val closeTag = "</$tag>"
                val sb = StringBuilder()
                var closed = false
                while (i < lines.size) {
                    val l = lines[i]
                    i++
                    if (l.trimStart().startsWith(closeTag, ignoreCase = true)) {
                        closed = true; break
                    }
                    sb.append(l).append('\n')
                }
                if (!closed) {
                    issues += ConfigIssue(Severity.ERROR, Code.OVPN_UNTERMINATED_BLOCK, lineNo, tag)
                }
                items += OvpnBlock(tag, sb.toString(), lineNo)
                continue
            }
            val name = tokens[0].removePrefix("--").lowercase()
            items += OvpnDirective(name, tokens.drop(1), lineNo)
        }
        return Result(OvpnDocument(items), issues)
    }

    /** Splits one line into tokens; returns null on a malformed escape. */
    fun tokenize(line: String): List<String>? {
        val out = ArrayList<String>()
        val cur = StringBuilder()
        var state = 0 // 0 initial, 1 dquote, 2 unquoted, 4 squote
        var backslash = false
        var idx = 0
        val n = line.length
        while (idx <= n) {
            val c: Char = if (idx < n) line[idx] else '\u0000'
            idx++
            var outC: Char? = null
            if (!backslash && c == '\\' && state != 4) {
                backslash = true
                continue
            }
            var done = false
            when (state) {
                0 -> if (!c.isWhitespace() && c != '\u0000') {
                    if (!backslash && (c == ';' || c == '#')) return out
                    when {
                        !backslash && c == '"' -> state = 1
                        !backslash && c == '\'' -> state = 4
                        else -> { outC = c; state = 2 }
                    }
                }
                2 -> if (!backslash && (c.isWhitespace() || c == '\u0000')) done = true else outC = c
                1 -> if (!backslash && c == '"') done = true else if (c == '\u0000') return null else outC = c
                4 -> if (c == '\'') done = true else if (c == '\u0000') return null else outC = c
            }
            if (backslash && outC != null && !(outC == '\\' || outC == '"' || outC.isWhitespace())) return null
            backslash = false
            if (outC != null && outC != '\u0000') cur.append(outC)
            if (done) {
                out += cur.toString()
                cur.setLength(0)
                state = 0
            }
            if (c == '\u0000') break
        }
        return out
    }

    /** Quotes a token so [tokenize] returns it unchanged. */
    fun quote(token: String): String {
        if (token.isNotEmpty() && token.none { it.isWhitespace() || it == '"' || it == '\\' || it == '\'' || it == '#' || it == ';' }) {
            return token
        }
        return "\"" + token.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
    }
}
