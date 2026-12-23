package io.github.rgoogoonani.wgclient.core.update

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** A published version of the Android app. */
data class Release(
    val version: Version,
    /** Release notes (Markdown); empty when they came from the feed. */
    val notes: String,
    /** File name to size; null when unknown. */
    val files: Map<String, Long>?,
)

/**
 * Finds the app's newest version among the releases of the wg-client
 * repository, which holds those of the Windows app too.
 */
object Releases {
    /** Where the releases are: GitHub, or a test server. */
    data class Source(
        val api: String,
        /** The page people see; files are below it. */
        val page: String,
    ) {
        /**
         * The same list for when the API refuses: it allows 60 requests an hour
         * per address, which everybody behind one VPN server shares.
         */
        val feed get() = "$page.atom"
        fun file(r: Release, name: String) = "$page/download/$TAG${r.version}/$name"
        fun page(r: Release) = "$page/tag/$TAG${r.version}"
    }

    val GITHUB = Source(
        api = "https://api.github.com/repos/rgoogoonani/wg-client/releases?per_page=100",
        page = "https://github.com/rgoogoonani/wg-client/releases",
    )

    const val SUMS = "SHA256SUMS.txt"
    private const val TAG = "android-v"
    private val ABIS = setOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")

    @Serializable
    private data class ApiRelease(
        @SerialName("tag_name") val tag: String = "",
        val draft: Boolean = false,
        val body: String? = null,
        val assets: List<ApiAsset> = emptyList(),
    )

    @Serializable
    private data class ApiAsset(val name: String = "", val size: Long = 0)

    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

    /** The answer of [Source.api]; throws when it is something else. */
    fun parseApi(text: String): List<Release> = json.decodeFromString<List<ApiRelease>>(text)
        .filter { !it.draft }
        .mapNotNull { r -> version(r.tag)?.let { Release(it, r.body.orEmpty(), r.assets.associate { a -> a.name to a.size }) } }

    /** The answer of [Source.feed]: only the tags matter. */
    fun parseFeed(text: String): List<Release> {
        require("<feed" in text) { "not a feed" }
        return Regex("""href="[^"]*/releases/tag/([^"/]+)"""").findAll(text)
            .mapNotNull { version(it.groupValues[1]) }.distinct().map { Release(it, "", null) }.toList()
    }

    private fun version(tag: String): Version? = tag.takeIf { it.startsWith(TAG) }?.let { Version.parse(it.removePrefix(TAG)) }

    /**
     * The version to offer to someone who has [installed], or null. People on
     * a final version are not offered test versions. A release whose files are
     * still being uploaded is left for the next check.
     */
    fun newest(all: List<Release>, installed: Version, abis: List<String>): Release? = all
        .filter { it.version > installed && (installed.isTest || !it.version.isTest) }
        .filter { it.files == null || SUMS in it.files && fileFor(it, abis) in it.files }
        .maxByOrNull { it.version }

    /** The APK for a phone with these [abis] (best first), or the one with everything. */
    fun fileFor(r: Release, abis: List<String>): String {
        fun name(abi: String) = "Green-Ping-Client-${r.version}-$abi.apk"
        val own = abis.firstOrNull { it in ABIS }?.let(::name)
        return if (own != null && (r.files == null || own in r.files)) own else name("universal")
    }

    /** SHA256SUMS.txt: file name to hash. */
    fun parseSums(text: String): Map<String, String> = text.lineSequence()
        .mapNotNull { Regex("""([0-9a-fA-F]{64})\s+\*?(.+)""").matchEntire(it.trim()) }
        .associate { it.groupValues[2] to it.groupValues[1].lowercase() }

    /**
     * What is new, in the app's language ("fa" or "en"). The notes hold the
     * Persian text, a line of dashes and the English text; the changes stand
     * under their own heading.
     */
    fun changes(notes: String, lang: String): String {
        val lines = notes.replace("\r\n", "\n").split('\n')
        val rule = lines.indexOfFirst { Regex("""-{3,}""").matches(it.trim()) }
        val part = when {
            rule < 0 -> lines
            lang == "fa" -> lines.subList(0, rule)
            else -> lines.subList(rule + 1, lines.size)
        }
        val heading = part.indexOfFirst { l -> l.startsWith("### ") && CHANGES.any { l.contains(it, ignoreCase = true) } }
        if (heading < 0) return part.joinToString("\n").trim()
        return part.drop(heading + 1).takeWhile { !it.startsWith("## ") && !it.startsWith("### ") }.joinToString("\n").trim()
    }

    private val CHANGES = listOf("تغییرات", "Changes", "What's new")
}
