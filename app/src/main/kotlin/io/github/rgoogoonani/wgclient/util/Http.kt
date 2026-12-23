package io.github.rgoogoonani.wgclient.util

import io.github.rgoogoonani.wgclient.BuildConfig
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Minimal HTTPS GET with size and time limits (no extra dependency). */
object Http {
    private const val MAX_BYTES = 8 * 1024 * 1024

    private const val MAX_REDIRECTS = 5

    /**
     * Follows redirects itself: HttpURLConnection stops at one from http to
     * https, which is what most subscription links do. Never back to http.
     */
    fun getBytes(url: String, timeoutMs: Int = 15_000, maxBytes: Int = MAX_BYTES): ByteArray {
        var u = URL(url)
        repeat(MAX_REDIRECTS + 1) {
            val (body, next) = get(u, timeoutMs, maxBytes)
            if (body != null) return body
            next ?: throw IOException("empty answer")
            if (u.protocol == "https" && next.protocol != "https") throw IOException("redirect to an insecure address")
            u = next
        }
        throw IOException("too many redirects")
    }

    /** One request: its body, or the address it redirects to. */
    private fun get(u: URL, timeoutMs: Int, maxBytes: Int): Pair<ByteArray?, URL?> {
        require(u.protocol == "https" || u.protocol == "http") { "unsupported URL" }
        val c = u.openConnection() as HttpURLConnection
        try {
            c.connectTimeout = timeoutMs
            c.readTimeout = timeoutMs
            c.instanceFollowRedirects = false
            c.setRequestProperty("User-Agent", "GreenPingClient/${BuildConfig.VERSION_NAME} (Android)")
            c.setRequestProperty("Accept", "*/*")
            val code = c.responseCode
            if (code in setOf(301, 302, 303, 307, 308)) {
                return null to URL(u, c.getHeaderField("Location") ?: throw IOException("HTTP $code"))
            }
            if (code !in 200..299) throw IOException("HTTP $code")
            c.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > maxBytes) throw IOException("response too large")
                }
                return out.toByteArray() to null
            }
        } finally {
            c.disconnect()
        }
    }

    fun getText(url: String, timeoutMs: Int = 15_000): String = String(getBytes(url, timeoutMs), Charsets.UTF_8)
}
