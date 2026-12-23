package io.github.rgoogoonani.wgclient.importer

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import io.github.rgoogoonani.wgclient.core.importer.ConfigImporter
import io.github.rgoogoonani.wgclient.core.importer.ImportReport
import io.github.rgoogoonani.wgclient.core.importer.NamedBytes
import io.github.rgoogoonani.wgclient.core.importer.SkippedFile
import io.github.rgoogoonani.wgclient.data.ConfigStore
import io.github.rgoogoonani.wgclient.util.Http
import io.github.rgoogoonani.wgclient.util.LogStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

/** Android side of importing: files/zips from the picker, text, QR, subscriptions. */
class Importer(private val context: Context, private val store: ConfigStore, private val log: LogStore) {

    data class Outcome(val report: ImportReport, val savedIds: List<Long>)

    private class TooLarge : IOException("file too large")

    private fun importer() = ConfigImporter(store.names())

    private fun displayName(uri: Uri): String = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "config"

    private fun readLimited(uri: Uri, max: Long): ByteArray {
        context.contentResolver.openInputStream(uri)?.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                if (out.size() > max) throw TooLarge()
            }
            return out.toByteArray()
        } ?: throw IOException("cannot open $uri")
    }

    /** Files and zip archives chosen by the user (any mix). */
    suspend fun importUris(uris: List<Uri>): Outcome = withContext(Dispatchers.IO) {
        val imp = importer()
        val reports = ArrayList<ImportReport>()
        val loose = ArrayList<NamedBytes>()
        val unread = ArrayList<SkippedFile>()
        for (uri in uris) {
            val name = displayName(uri)
            try {
                val bytes = readLimited(uri, ConfigImporter.MAX_TOTAL_BYTES)
                if (name.endsWith(".zip", true) || isZip(bytes)) reports += imp.importZip(bytes, name)
                else loose += NamedBytes(name, bytes)
            } catch (e: Exception) {
                // Too large, gone, or (SecurityException) no longer shared with this app.
                log.add("import", "$name: ${e.message}")
                unread += SkippedFile(name, if (e is TooLarge) SkippedFile.Reason.TOO_LARGE else SkippedFile.Reason.UNSUPPORTED_TYPE, e.message)
            }
        }
        if (loose.isNotEmpty()) reports += imp.importFiles(loose)
        reports += ImportReport(emptyList(), unread)
        save(merge(reports))
    }

    suspend fun importText(text: String, source: String): Outcome = withContext(Dispatchers.IO) {
        save(importer().importText(text, "Config", source))
    }

    /** A subscription URL: a list of configs or vpn:// keys (plain or base64). */
    suspend fun fetchSubscription(url: String): ImportReport = withContext(Dispatchers.IO) {
        val bytes = Http.getBytes(url, maxBytes = ConfigImporter.MAX_TOTAL_BYTES.toInt())
        val text = decodeSubscription(bytes)
        // Names only have to differ within the subscription: compared with the saved
        // configs, every refresh would find its own names taken and rename them.
        if (isZip(bytes)) ConfigImporter().importZip(bytes, "subscription.zip")
        else ConfigImporter().importText(text, "Config", "subscription")
    }

    private fun decodeSubscription(bytes: ByteArray): String {
        val text = String(bytes, Charsets.UTF_8).trim()
        if (text.contains("[Interface]", ignoreCase = true) || text.contains("vpn://") || text.contains("client")) return text
        // Many panels serve the list base64-encoded, some with the URL alphabet.
        return runCatching { String(java.util.Base64.getMimeDecoder().decode(text.replace('-', '+').replace('_', '/')), Charsets.UTF_8) }.getOrDefault(text)
    }

    private fun isZip(b: ByteArray) = b.size > 4 && b[0] == 'P'.code.toByte() && b[1] == 'K'.code.toByte()

    private fun merge(reports: List<ImportReport>) =
        ImportReport(reports.flatMap { it.imported }, reports.flatMap { it.skipped })

    private suspend fun save(report: ImportReport): Outcome {
        val ids = if (report.imported.isEmpty()) emptyList() else store.addAll(report.imported)
        log.add("import", "imported ${report.imported.size}, skipped ${report.skipped.size}")
        return Outcome(report, ids)
    }
}
