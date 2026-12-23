package io.github.rgoogoonani.wgclient.core.importer

import io.github.rgoogoonani.wgclient.core.config.ConfigException
import io.github.rgoogoonani.wgclient.core.config.ConfigIssue
import io.github.rgoogoonani.wgclient.core.config.Protocol
import io.github.rgoogoonani.wgclient.core.config.ovpn.OvpnParser
import io.github.rgoogoonani.wgclient.core.config.ovpn.OvpnProfile
import io.github.rgoogoonani.wgclient.core.config.wg.WgParser
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.charset.Charset
import java.util.zip.ZipException
import java.util.zip.ZipInputStream

/** A config ready to be stored. */
data class ImportedConfig(
    val name: String,
    val protocol: Protocol,
    /** Self-contained config text (OpenVPN files are inlined). */
    val text: String,
    /** Where it came from, e.g. "configs.zip/iran/server1.conf". */
    val source: String,
    val warnings: List<ConfigIssue> = emptyList(),
    val username: String? = null,
    val password: String? = null,
)

data class SkippedFile(val path: String, val reason: Reason, val detail: String? = null) {
    enum class Reason {
        TOO_LARGE, UNSUPPORTED_TYPE, INVALID_CONFIG, UNSUPPORTED_PROTOCOL, EMPTY,
        NESTED_TOO_DEEP, ENCRYPTED_ARCHIVE, CORRUPT_ARCHIVE, TOO_MANY_FILES,
    }
}

data class ImportReport(val imported: List<ImportedConfig>, val skipped: List<SkippedFile>) {
    operator fun plus(o: ImportReport) = ImportReport(imported + o.imported, skipped + o.skipped)
    companion object {
        val EMPTY = ImportReport(emptyList(), emptyList())
    }
}

/** A file handed to the importer (from a picker, a share intent or a zip). */
class NamedBytes(val path: String, val bytes: ByteArray) {
    val fileName: String get() = path.substringAfterLast('/').substringAfterLast('\\')
    val extension: String get() = fileName.substringAfterLast('.', "").lowercase()
    val baseName: String get() = fileName.substringBeforeLast('.').ifBlank { fileName }
}

/**
 * Turns files, archives and pasted text into configs. All rules for bulk
 * import live here so Android, tests and (conceptually) the Windows client
 * behave the same:
 *  - zip archives are scanned recursively (nested folders and up to two
 *    levels of nested zips),
 *  - .conf (WireGuard/AmneziaWG or OpenVPN by content), .ovpn and text files
 *    containing `vpn://` keys are accepted,
 *  - files referenced by .ovpn profiles are looked up next to them and inlined,
 *  - names come from the file name, duplicates get " (2)", " (3)", ...
 *  - files larger than 1 MB are skipped.
 */
class ConfigImporter(existingNames: Collection<String> = emptyList()) {

    companion object {
        const val MAX_FILE_BYTES = 1L * 1024 * 1024
        const val MAX_TOTAL_BYTES = 64L * 1024 * 1024
        const val MAX_ENTRIES = 5000
        const val MAX_ZIP_DEPTH = 2

        private val CONFIG_EXTENSIONS = setOf("conf", "ovpn")
        private val TEXT_EXTENSIONS = setOf("txt", "vpn", "key", "json", "")
        private val RESOURCE_EXTENSIONS = setOf("crt", "cer", "pem", "key", "p12", "pfx", "der", "csr", "tlsauth", "auth")
    }

    private val usedNames = existingNames.map { it.lowercase() }.toMutableSet()

    /** Returns [base] or "base (n)" so that names stay unique. */
    fun uniqueName(base: String): String {
        val clean = base.trim().ifEmpty { "Config" }.take(64)
        var name = clean
        var n = 2
        while (name.lowercase() in usedNames) name = "$clean ($n)".also { n++ }
        usedNames += name.lowercase()
        return name
    }

    /** Imports pasted or shared text (a config or one or more vpn:// keys). */
    fun importText(text: String, suggestedName: String = "Config", source: String = "clipboard"): ImportReport =
        importOne(NamedBytes(source, text.toByteArray(Charsets.UTF_8)), suggestedName, emptyMap())

    /** Imports a set of picked files; zips are expanded, the rest are treated as one folder. */
    fun importFiles(files: List<NamedBytes>): ImportReport {
        var report = ImportReport.EMPTY
        val loose = ArrayList<NamedBytes>()
        for (f in files) {
            if (f.extension == "zip" || isZip(f.bytes)) {
                report += importZip(f.bytes, f.fileName)
            } else loose += f
        }
        return report + importFolder(loose, prefix = "")
    }

    fun importZip(stream: InputStream, archiveName: String): ImportReport {
        val bytes = readLimited(stream, MAX_TOTAL_BYTES)
            ?: return ImportReport(emptyList(), listOf(SkippedFile(archiveName, SkippedFile.Reason.TOO_LARGE)))
        return importZip(bytes, archiveName)
    }

    fun importZip(bytes: ByteArray, archiveName: String, depth: Int = 0): ImportReport {
        if (depth > MAX_ZIP_DEPTH) {
            return ImportReport(emptyList(), listOf(SkippedFile(archiveName, SkippedFile.Reason.NESTED_TOO_DEEP)))
        }
        val expanded = expandZip(bytes, archiveName)
        var report = ImportReport(emptyList(), expanded.skipped)
        val (zips, others) = expanded.files.partition { it.extension == "zip" }
        for (z in zips) report += importZip(z.bytes, z.path, depth + 1)
        report += importFolder(others, prefix = "")
        return report
    }

    private class Expanded(val files: List<NamedBytes>, val skipped: List<SkippedFile>)

    private fun expandZip(bytes: ByteArray, archiveName: String): Expanded {
        val charsets = listOf(Charsets.UTF_8, runCatching { Charset.forName("IBM437") }.getOrNull(), Charsets.ISO_8859_1)
            .filterNotNull()
        var lastError: Exception? = null
        for (cs in charsets) {
            try {
                return expandZipWith(bytes, archiveName, cs)
            } catch (e: IllegalArgumentException) {
                lastError = e // malformed file name for this charset, try the next
            }
        }
        return Expanded(emptyList(), listOf(SkippedFile(archiveName, SkippedFile.Reason.CORRUPT_ARCHIVE, lastError?.message)))
    }

    private fun expandZipWith(bytes: ByteArray, archiveName: String, cs: Charset): Expanded {
        val files = ArrayList<NamedBytes>()
        val skipped = ArrayList<SkippedFile>()
        var total = 0L
        var count = 0
        try {
            ZipInputStream(ByteArrayInputStream(bytes), cs).use { zin ->
                while (true) {
                    val e = zin.nextEntry ?: break
                    if (++count > MAX_ENTRIES) {
                        skipped += SkippedFile(archiveName, SkippedFile.Reason.TOO_MANY_FILES)
                        break
                    }
                    val path = e.name.replace('\\', '/')
                    if (e.isDirectory || isJunkPath(path)) continue
                    val data = readLimited(zin, MAX_FILE_BYTES)
                    if (data == null) {
                        skipped += SkippedFile("$archiveName/$path", SkippedFile.Reason.TOO_LARGE)
                        continue
                    }
                    total += data.size
                    if (total > MAX_TOTAL_BYTES) {
                        skipped += SkippedFile(archiveName, SkippedFile.Reason.TOO_LARGE)
                        break
                    }
                    files += NamedBytes("$archiveName/$path", data)
                }
            }
        } catch (e: ZipException) {
            val reason = if (e.message?.contains("encrypt", true) == true) SkippedFile.Reason.ENCRYPTED_ARCHIVE
            else SkippedFile.Reason.CORRUPT_ARCHIVE
            skipped += SkippedFile(archiveName, reason, e.message)
        }
        if (count == 0 && skipped.isEmpty()) {
            skipped += SkippedFile(archiveName, SkippedFile.Reason.CORRUPT_ARCHIVE, "no entries")
        }
        return Expanded(files, skipped)
    }

    private fun isJunkPath(path: String): Boolean {
        val name = path.substringAfterLast('/')
        return path.startsWith("__MACOSX/") || path.contains("/__MACOSX/") || name.startsWith(".") ||
            name.equals("Thumbs.db", true) || name.equals("desktop.ini", true)
    }

    /** Imports files that live together (one folder / one picker selection). */
    private fun importFolder(files: List<NamedBytes>, prefix: String): ImportReport {
        val imported = ArrayList<ImportedConfig>()
        val skipped = ArrayList<SkippedFile>()
        val index = files.associateBy { normalize(it.path) }
        for (f in files.sortedBy { it.path.lowercase() }) {
            val ext = f.extension
            val isCandidate = ext in CONFIG_EXTENSIONS || ext in TEXT_EXTENSIONS
            if (!isCandidate) {
                if (ext !in RESOURCE_EXTENSIONS) skipped += SkippedFile(prefix + f.path, SkippedFile.Reason.UNSUPPORTED_TYPE)
                continue
            }
            // ".key" files are usually OpenVPN keys; only treat them as configs if they contain one.
            val resolver = { ref: String -> resolveRelative(f, ref, index, files) }
            val r = importOne(f, f.baseName, resolver)
            if (ext == "key" && r.imported.isEmpty()) continue
            if (ext == "json" && r.imported.isEmpty()) {
                skipped += SkippedFile(prefix + f.path, SkippedFile.Reason.UNSUPPORTED_TYPE)
                continue
            }
            imported += r.imported
            skipped += r.skipped
        }
        return ImportReport(imported, skipped)
    }

    private fun importOne(f: NamedBytes, suggestedName: String, resolveMap: Map<String, NamedBytes>): ImportReport =
        importOne(f, suggestedName) { ref -> resolveMap[normalize(ref)]?.bytes }

    private fun importOne(f: NamedBytes, suggestedName: String, resolver: (String) -> ByteArray?): ImportReport {
        if (f.bytes.size > MAX_FILE_BYTES) return ImportReport(emptyList(), listOf(SkippedFile(f.path, SkippedFile.Reason.TOO_LARGE)))
        if (f.bytes.any { it.toInt() == 0 }) {
            return ImportReport(emptyList(), listOf(SkippedFile(f.path, SkippedFile.Reason.UNSUPPORTED_TYPE)))
        }
        val text = String(f.bytes, Charsets.UTF_8).removePrefix("\uFEFF").replace("\r\n", "\n")
        if (text.isBlank()) return ImportReport(emptyList(), listOf(SkippedFile(f.path, SkippedFile.Reason.EMPTY)))

        val keys = AmneziaKey.findKeys(text)
        if (keys.isNotEmpty() && !WgParser.looksLikeWg(text)) {
            val imported = ArrayList<ImportedConfig>()
            val skipped = ArrayList<SkippedFile>()
            keys.forEachIndexed { i, key ->
                val label = if (keys.size > 1) "${f.path}#${i + 1}" else f.path
                val decoded = runCatching { AmneziaKey.decode(key) }.getOrNull()
                if (decoded == null) {
                    skipped += SkippedFile(label, SkippedFile.Reason.INVALID_CONFIG, "vpn:// key")
                    return@forEachIndexed
                }
                for (u in decoded.unsupported) skipped += SkippedFile(label, SkippedFile.Reason.UNSUPPORTED_PROTOCOL, u)
                for (e in decoded.entries) {
                    val r = parseConfigText(e.config, e.name, label) { null }
                    imported += r.imported
                    skipped += r.skipped
                }
            }
            return ImportReport(imported, skipped)
        }
        return parseConfigText(text, suggestedName, f.path, resolver)
    }

    private fun parseConfigText(text: String, name: String, source: String, resolver: (String) -> ByteArray?): ImportReport {
        if (WgParser.looksLikeWg(text) || text.contains("[Interface]", ignoreCase = true)) {
            val parts = splitWg(text)
            if (parts.size > 1) {
                return parts.mapIndexed { i, (label, part) -> parseConfigText(part, label ?: name, "$source#${i + 1}", resolver) }
                    .reduce(ImportReport::plus)
            }
            val res = WgParser.parse(text)
            val cfg = res.config
                ?: return ImportReport(emptyList(), listOf(SkippedFile(source, SkippedFile.Reason.INVALID_CONFIG, res.errors.joinToString("; "))))
            val proto = if (cfg.isAmnezia) Protocol.AMNEZIAWG else Protocol.WIREGUARD
            return ImportReport(listOf(ImportedConfig(uniqueName(name), proto, text.trim() + "\n", source, res.warnings)), emptyList())
        }
        if (OvpnParser.looksLikeOvpn(text)) {
            return try {
                val p = OvpnProfile.build(text, resolver)
                ImportReport(
                    listOf(
                        ImportedConfig(
                            uniqueName(name), Protocol.OPENVPN, p.text, source, p.warnings,
                            username = p.embeddedUsername, password = p.embeddedPassword,
                        ),
                    ),
                    emptyList(),
                )
            } catch (e: ConfigException) {
                ImportReport(emptyList(), listOf(SkippedFile(source, SkippedFile.Reason.INVALID_CONFIG, e.issues.filter { it.isError }.joinToString("; "))))
            }
        }
        return ImportReport(emptyList(), listOf(SkippedFile(source, SkippedFile.Reason.UNSUPPORTED_TYPE)))
    }

    /**
     * Subscriptions and chat messages often hold several WireGuard configs in
     * one text. Splits them at each [Interface]; a comment right above (or a
     * "# Name = x" line) names the config.
     */
    private fun splitWg(text: String): List<Pair<String?, String>> {
        val lines = text.lines()
        val header = Regex("(?i)\\s*\\[interface]\\s*(#.*)?")
        fun comment(l: String) = l.trimStart().firstOrNull().let { it == '#' || it == ';' }
        val starts = lines.indices.filter { header.matches(lines[it]) }.map { i ->
            var s = i
            while (s > 0 && comment(lines[s - 1])) s--
            s
        }
        if (starts.size < 2) return listOf(null to text)
        return starts.mapIndexed { n, from ->
            val part = lines.subList(from, starts.getOrElse(n + 1) { lines.size })
            val notes = part.filter(::comment).map { it.trim().trimStart('#', ';').trim() }
            val named = notes.firstNotNullOfOrNull { Regex("(?i)name\\s*[=:]\\s*(.+)").matchEntire(it)?.groupValues?.get(1) }
            val above = part.takeWhile(::comment).lastOrNull()?.trim()?.trimStart('#', ';')?.trim()
            val label = (named ?: above)?.takeIf { it.isNotBlank() && it.length <= 64 && '=' !in it }
            label to part.joinToString("\n")
        }
    }

    /**
     * Finds a file referenced from an .ovpn profile: next to the profile,
     * then by exact path, then by unique file name anywhere in the set.
     */
    private fun resolveRelative(from: NamedBytes, ref: String, index: Map<String, NamedBytes>, all: List<NamedBytes>): ByteArray? {
        val cleanRef = ref.replace('\\', '/').trim().trim('"')
        val dir = from.path.replace('\\', '/').substringBeforeLast('/', "")
        val candidates = listOfNotNull(
            if (dir.isNotEmpty()) "$dir/$cleanRef" else cleanRef,
            cleanRef,
            if (dir.isNotEmpty()) "$dir/${cleanRef.substringAfterLast('/')}" else cleanRef.substringAfterLast('/'),
        )
        for (c in candidates) index[normalize(c)]?.let { return it.bytes }
        val base = cleanRef.substringAfterLast('/').lowercase()
        val matches = all.filter { it.fileName.lowercase() == base }
        return matches.singleOrNull()?.bytes
            ?: matches.firstOrNull { it.path.replace('\\', '/').substringBeforeLast('/', "") == dir }?.bytes
    }

    private fun normalize(path: String): String {
        val parts = ArrayList<String>()
        for (seg in path.replace('\\', '/').split('/')) {
            when (seg) {
                "", "." -> {}
                ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.lastIndex)
                else -> parts += seg
            }
        }
        return parts.joinToString("/").lowercase()
    }

    private fun isZip(b: ByteArray) = b.size >= 4 && b[0] == 'P'.code.toByte() && b[1] == 'K'.code.toByte() &&
        b[2].toInt() == 3 && b[3].toInt() == 4

    /** Reads at most [limit] bytes; returns null when the stream is longer. */
    private fun readLimited(input: InputStream, limit: Long): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > limit) return null
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }
}
