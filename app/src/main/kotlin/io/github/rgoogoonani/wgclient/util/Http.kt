package io.github.rgoogoonani.wgclient.util

import io.github.rgoogoonani.wgclient.BuildConfig
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

class HttpError(val code: Int) : IOException("HTTP $code")

/** Minimal HTTP GET with size and time limits (no extra dependency). */
object Http {
    private const val MAX_BYTES = 8 * 1024 * 1024

    private const val MAX_REDIRECTS = 5

    /**
     * Follows redirects itself: HttpURLConnection stops at one from http to
     * https, which is what most subscription links do. Never back to http.
     */
    private fun open(url: String, timeoutMs: Int, headers: Map<String, String> = emptyMap()): HttpURLConnection {
        var u = URL(url)
        repeat(MAX_REDIRECTS + 1) {
            require(u.protocol == "https" || u.protocol == "http") { "unsupported URL" }
            val c = u.openConnection() as HttpURLConnection
            var answered = false
            try {
                c.connectTimeout = timeoutMs
                c.readTimeout = timeoutMs
                c.instanceFollowRedirects = false
                c.setRequestProperty("User-Agent", "GreenPingClient/${BuildConfig.VERSION_NAME} (Android)")
                c.setRequestProperty("Accept", "*/*")
                headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
                val code = c.responseCode
                if (code in setOf(301, 302, 303, 307, 308)) {
                    val next = URL(u, c.getHeaderField("Location") ?: throw IOException("HTTP $code"))
                    if (u.protocol == "https" && next.protocol != "https") throw IOException("redirect to an insecure address")
                    u = next
                } else {
                    if (code !in 200..299) throw HttpError(code)
                    answered = true
                    return c
                }
            } finally {
                if (!answered) c.disconnect()
            }
        }
        throw IOException("too many redirects")
    }

    fun getBytes(url: String, timeoutMs: Int = 15_000, maxBytes: Int = MAX_BYTES): ByteArray {
        val c = open(url, timeoutMs)
        try {
            c.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > maxBytes) throw IOException("response too large")
                }
                return out.toByteArray()
            }
        } finally {
            c.disconnect()
        }
    }

    /**
     * Downloads to [file], going on where an earlier try stopped. [progress]
     * gets the bytes so far and in all (-1 when unknown); it may throw to stop.
     */
    fun download(url: String, file: File, timeoutMs: Int = 20_000, progress: (Long, Long) -> Unit) {
        val from = file.length()
        // Without "identity" Android asks for gzip, and then the sizes mean nothing.
        val whole = mapOf("Accept-Encoding" to "identity")
        val c = try {
            open(url, timeoutMs, if (from > 0) whole + ("Range" to "bytes=$from-") else whole)
        } catch (e: HttpError) {
            // 416: there is nothing after what is here already, so it can't be right.
            if (e.code != 416) throw e
            open(url, timeoutMs, whole)
        }
        try {
            // 206: the rest of the file. 200: a server that starts over.
            val resumed = c.responseCode == HttpURLConnection.HTTP_PARTIAL
            var done = if (resumed) from else 0L
            val total = c.contentLengthLong.let { if (it < 0) -1 else done + it }
            FileOutputStream(file, resumed).use { out ->
                c.inputStream.use { input ->
                    val buf = ByteArray(64 * 1024)
                    progress(done, total)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        progress(done, total)
                    }
                }
            }
            if (total in (done + 1)..Long.MAX_VALUE) throw IOException("connection closed at $done of $total bytes")
        } finally {
            c.disconnect()
        }
    }

    fun getText(url: String, timeoutMs: Int = 15_000): String = String(getBytes(url, timeoutMs), Charsets.UTF_8)
}
