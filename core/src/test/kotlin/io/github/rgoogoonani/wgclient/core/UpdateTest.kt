package io.github.rgoogoonani.wgclient.core

import io.github.rgoogoonani.wgclient.core.update.Release
import io.github.rgoogoonani.wgclient.core.update.Releases
import io.github.rgoogoonani.wgclient.core.update.Version
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UpdateTest {
    private fun v(s: String) = Version.parse(s)!!
    private val phone = listOf("arm64-v8a", "armeabi-v7a", "armeabi")

    private fun api(vararg tags: String, files: (String) -> List<String> = ::allFiles) = tags.joinToString(",", "[", "]") { tag ->
        val assets = files(tag.substringAfter("-v")).joinToString(",") { """{"name":"$it","size":10,"browser_download_url":"x"}""" }
        """{"tag_name":"$tag","draft":false,"prerelease":true,"body":"notes of $tag","assets":[$assets]}"""
    }

    private fun allFiles(version: String) =
        listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86", "universal").map { "Green-Ping-Client-$version-$it.apk" } + "SHA256SUMS.txt"

    private fun offered(json: String, installed: String) = Releases.newest(Releases.parseApi(json), v(installed), phone)?.version?.toString()

    @Test
    fun versionsInOrder() {
        // The example of semver.org, and the versions this app really has.
        val order = listOf(
            "1.0.0-alpha", "1.0.0-alpha.1", "1.0.0-alpha.beta", "1.0.0-beta", "1.0.0-beta.2", "1.0.0-beta.9", "1.0.0-beta.10",
            "1.0.0-beta.11", "1.0.0-rc.1", "1.0.0", "1.0.1-beta.1", "1.0.1", "1.2.0", "1.10.0", "2.0.0",
        ).map(::v)
        assertEquals(order, order.shuffled().sorted())
        for (i in order.indices) for (j in order.indices) assertEquals(i.compareTo(j), order[i].compareTo(order[j]).coerceIn(-1, 1), "${order[i]} and ${order[j]}")
        assertEquals(v("1.0.0+5"), v("1.0.0"))
        listOf("", "1", "1.0", "v1.0.0", "1.0.0-", "1.0.0-beta..1", "1.0.0 ", "99999999999.0.0").forEach { assertNull(Version.parse(it), it) }
    }

    @Test
    fun findsTheNewestAndroidVersion() {
        val list = api("windows-v1.0.0-beta.30", "android-v1.0.0-beta.9", "android-v1.0.0-beta.10", "android-v1.0.0-beta.2", "windows-v2.0.0", "v3.0.0", "android-vnext")
        assertEquals("1.0.0-beta.10", offered(list, "1.0.0-beta.5"))
        assertNull(offered(list, "1.0.0-beta.10"))
        assertNull(offered(list, "1.0.0-beta.11"))
        assertNull(offered("[]", "1.0.0-beta.5"))
    }

    @Test
    fun testVersionsAreForThoseWhoHaveOne() {
        val list = api("android-v1.1.0-beta.1", "android-v1.0.1", "android-v1.0.0")
        assertEquals("1.1.0-beta.1", offered(list, "1.0.0-beta.9"))
        assertEquals("1.0.1", offered(list, "1.0.0"))
        assertEquals("1.0.0", offered(api("android-v1.0.0"), "1.0.0-beta.9"))
        assertNull(offered(list, "1.0.1"))
    }

    @Test
    fun draftsAndHalfUploadedReleasesWait() {
        assertNull(offered(api("android-v1.0.0-beta.6").replace("\"draft\":false", "\"draft\":true"), "1.0.0-beta.5"))
        val busy = api("android-v1.0.0-beta.7", "android-v1.0.0-beta.6") { v -> if (v.endsWith("7")) allFiles(v).dropLast(1) else allFiles(v) }
        assertEquals("1.0.0-beta.6", offered(busy, "1.0.0-beta.5"))
        val noApk = api("android-v1.0.0-beta.7") { listOf("SHA256SUMS.txt") }
        assertNull(offered(noApk, "1.0.0-beta.5"))
    }

    @Test
    fun picksTheFileForThePhone() {
        val r = Releases.parseApi(api("android-v1.0.0-beta.6")).single()
        assertEquals("Green-Ping-Client-1.0.0-beta.6-arm64-v8a.apk", Releases.fileFor(r, phone))
        assertEquals("Green-Ping-Client-1.0.0-beta.6-armeabi-v7a.apk", Releases.fileFor(r, listOf("armeabi-v7a", "armeabi")))
        assertEquals("Green-Ping-Client-1.0.0-beta.6-universal.apk", Releases.fileFor(r, listOf("riscv64")))
        assertEquals("Green-Ping-Client-1.0.0-beta.6-universal.apk", Releases.fileFor(r.copy(files = mapOf("Green-Ping-Client-1.0.0-beta.6-universal.apk" to 1L)), phone))
        assertEquals(
            "https://github.com/rgoogoonani/wg-client/releases/download/android-v1.0.0-beta.6/SHA256SUMS.txt",
            Releases.GITHUB.file(r, Releases.SUMS),
        )
    }

    @Test
    fun feedWhenTheApiRefuses() {
        val feed = """
            <?xml version="1.0" encoding="UTF-8"?>
            <feed xmlns="http://www.w3.org/2005/Atom" xml:lang="en-US">
              <link type="text/html" rel="alternate" href="https://github.com/rgoogoonani/wg-client/releases"/>
              <entry>
                <id>tag:github.com,2008:Repository/1/windows-v1.0.0-beta.9</id>
                <link rel="alternate" type="text/html" href="https://github.com/rgoogoonani/wg-client/releases/tag/windows-v1.0.0-beta.9"/>
              </entry>
              <entry>
                <link rel="alternate" type="text/html" href="https://github.com/rgoogoonani/wg-client/releases/tag/android-v1.0.0-beta.6"/>
                <content type="html">&lt;a href="https://github.com/rgoogoonani/wg-client/releases/tag/android-v1.0.0-beta.4"&gt;</content>
              </entry>
            </feed>
        """.trimIndent()
        val r = Releases.newest(Releases.parseFeed(feed), v("1.0.0-beta.5"), phone)!!
        assertEquals("1.0.0-beta.6", r.version.toString())
        assertEquals("Green-Ping-Client-1.0.0-beta.6-arm64-v8a.apk", Releases.fileFor(r, phone))
        assertFails { Releases.parseFeed("<html>blocked</html>") }
        assertFails { Releases.parseApi("""{"message":"API rate limit exceeded"}""") }
    }

    @Test
    fun sums() {
        val hash = "FA419fbe9d2ea1c4a99801929fd1d0be187f0d214c406c9a78f00d9fd446811c"
        assertEquals(mapOf("a.apk" to hash.lowercase(), "b c.apk" to hash.lowercase()), Releases.parseSums("$hash  a.apk\r\n$hash *b c.apk\nrubbish\n"))
    }

    @Test
    fun changesInBothLanguages() {
        val notes = "## نام\n\n**کدام فایل؟**\n\n### تغییرات بتا ۶\n- یک\n- دو\n\n### وضعیت\nمتن\n\n---\n\n### English\nBeta 6.\n\n### Changes\n- one\n\n### Licenses\nGPL"
        assertEquals("- یک\n- دو", Releases.changes(notes, "fa"))
        assertEquals("- one", Releases.changes(notes, "en"))
        assertEquals("- one", Releases.changes(notes.replace("\n", "\r\n"), "en"))
        assertEquals("only this", Releases.changes("only this", "fa"))
        assertTrue(Releases.changes("fa\n---\n### English\nFixed: x", "en").endsWith("Fixed: x"))
        assertEquals("", Releases.changes("", "fa"))
    }

    @Test
    fun theFeedHasNoSizes() = assertNull(Releases.parseFeed("<feed href=\"/releases/tag/android-v1.0.0\"/>").single<Release>().files)
}
