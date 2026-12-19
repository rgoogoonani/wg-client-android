package io.github.rgoogoonani.wgclient.util

import io.github.rgoogoonani.wgclient.BuildConfig
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Minimal HTTPS GET with size and time limits (no extra dependency). */
object Http {
    private const val MAX_BYTES = 8 * 1024 * 1024

    fun getBytes(url: String, timeoutMs: Int = 15_000, maxBytes: Int = MAX_BYTES): ByteArray {
        val u = URL(url)
        require(u.protocol == "https" || u.protocol == "http") { "unsupported URL" }
        val c = u.openConnection() as HttpURLConnection
        try {
            c.connectTimeout = timeoutMs
            c.readTimeout = timeoutMs
            c.instanceFollowRedirects = true
            c.setRequestProperty("User-Agent", "GreenPingClient/${BuildConfig.VERSION_NAME} (Android)")
            c.setRequestProperty("Accept", "*/*")
            val code = c.responseCode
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
                return out.toByteArray()
            }
        } finally {
            c.disconnect()
        }
    }

    fun getText(url: String, timeoutMs: Int = 15_000): String = String(getBytes(url, timeoutMs), Charsets.UTF_8)
}
