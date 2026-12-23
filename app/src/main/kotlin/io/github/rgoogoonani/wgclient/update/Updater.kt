package io.github.rgoogoonani.wgclient.update

import android.content.Context
import android.os.Build
import io.github.rgoogoonani.wgclient.BuildConfig
import io.github.rgoogoonani.wgclient.core.update.Release
import io.github.rgoogoonani.wgclient.core.update.Releases
import io.github.rgoogoonani.wgclient.core.update.Version
import io.github.rgoogoonani.wgclient.util.Http
import io.github.rgoogoonani.wgclient.util.LogStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.security.MessageDigest

enum class UpdateProblem { CHECK, DOWNLOAD, DAMAGED }

/** What the app knows about newer versions of itself. */
data class UpdateStatus(
    /** A version newer than this one. */
    val available: Release? = null,
    /** "Later" was pressed for it: no card and no notification any more. */
    val later: Boolean = false,
    val checking: Boolean = false,
    /** The last check that got an answer; 0 = never. */
    val checkedAt: Long = 0,
    /** 0..1 while downloading. */
    val progress: Float? = null,
    /** Downloaded and verified. */
    val file: File? = null,
    val problem: UpdateProblem? = null,
)

/**
 * Looks for newer versions on GitHub, downloads one when the user asks and
 * verifies it. Android's installer does the rest, and only accepts an APK
 * signed with the key of the installed app.
 */
class Updater(
    private val context: Context,
    private val scope: CoroutineScope,
    private val log: LogStore,
    private val source: Releases.Source = defaultSource(),
    private val installed: Version? = Version.parse(BuildConfig.VERSION_NAME),
    private val abis: List<String> = Build.SUPPORTED_ABIS.toList(),
    private val stateFile: File = File(context.filesDir, "update.json"),
    private val dir: File = File(context.cacheDir, "update"),
) {
    @Serializable
    private data class Saved(
        val version: String? = null,
        val notes: String = "",
        val files: Map<String, Long>? = null,
        val checkedAt: Long = 0,
        val later: String? = null,
        val notified: String? = null,
    )

    private val json = Json { ignoreUnknownKeys = true }
    private var saved = runCatching { json.decodeFromString<Saved>(stateFile.readText()) }.getOrDefault(Saved())
    private val lock = Mutex()
    private var triedAt = 0L
    private var job: Job? = null

    private val _status = MutableStateFlow(fromSaved())
    val status: StateFlow<UpdateStatus> = _status.asStateFlow()

    /** Downloads the user asked for, ready for the installer once the window is there. */
    private val ready = Channel<File>(Channel.CONFLATED)
    val installs = ready.receiveAsFlow()

    private fun fromSaved(): UpdateStatus {
        val r = saved.version?.let(Version::parse)?.let { Release(it, saved.notes, saved.files) }
            // Not after the update was installed.
            ?.takeIf { installed != null && it.version > installed }
        if (r == null) dir.deleteRecursively()
        return UpdateStatus(available = r, later = r != null && saved.later == saved.version, checkedAt = saved.checkedAt)
    }

    @Synchronized
    private fun save(change: (Saved) -> Saved) {
        saved = change(saved)
        runCatching { stateFile.writeText(json.encodeToString(Saved.serializer(), saved)) }
    }

    /** True when it is time to look again: twice a day, and half an hour after a failure. */
    fun due(now: Long = System.currentTimeMillis()): Boolean =
        // A clock that was set back must not stop the checks.
        now - _status.value.checkedAt !in 0 until CHECK_EVERY_MS && now - triedAt !in 0 until RETRY_MS

    /** Asks GitHub; false when it could not be reached. */
    suspend fun check(): Boolean = lock.withLock {
        withContext(Dispatchers.IO) {
            triedAt = System.currentTimeMillis()
            _status.update { it.copy(checking = true, problem = null) }
            val all = releases()
            if (all == null) {
                _status.update { it.copy(checking = false, problem = UpdateProblem.CHECK) }
                return@withContext false
            }
            val found = installed?.let { Releases.newest(all, it, abis) }
            val now = System.currentTimeMillis()
            save { it.copy(version = found?.version?.toString(), notes = found?.notes.orEmpty(), files = found?.files, checkedAt = now) }
            log.add("update", if (found == null) "this is the latest version" else "version ${found.version} is available")
            _status.update {
                val same = found != null && it.available?.version == found.version
                it.copy(
                    available = found, checking = false, checkedAt = now,
                    later = found != null && saved.later == found.version.toString(),
                    file = it.file.takeIf { same },
                )
            }
            true
        }
    }

    private suspend fun releases(): List<Release>? {
        val start = System.nanoTime()
        return askForReleases() ?: run {
            // No answer within seconds: often a phone that is just changing networks.
            // One that waited for a blocked server doesn't get a second wait.
            if (System.nanoTime() - start > QUICK_NS) return null
            delay(RETRY_PAUSE_MS)
            askForReleases()
        }
    }

    private fun askForReleases(): List<Release>? =
        runCatching { Releases.parseApi(Http.getText(source.api)) }
            .recoverCatching {
                log.add("update", "release list: ${it.message?.take(120)}, trying the feed")
                Releases.parseFeed(Http.getText(source.feed))
            }
            .onFailure { log.add("update", "check failed: ${it.message?.take(120)}") }
            .getOrNull()

    /** True once per version, for the notification. */
    fun shouldNotify(): Boolean {
        val s = _status.value
        val v = s.available?.version?.toString() ?: return false
        if (s.later || saved.notified == v) return false
        save { it.copy(notified = v) }
        return true
    }

    /** Hides the card on the home page until there is an even newer version. */
    fun later() {
        val r = _status.value.available ?: return
        save { it.copy(later = r.version.toString()) }
        _status.update { it.copy(later = true) }
    }

    /** Shows a given state (screenshot tests). */
    internal fun show(s: UpdateStatus) {
        _status.value = s
    }

    fun page(r: Release) = source.page(r)

    /** The file for this phone and its size. */
    fun size(r: Release): Long? = r.files?.get(Releases.fileFor(r, abis))

    fun download() {
        val r = _status.value.available ?: return
        if (job?.isActive == true) return
        // The system may have emptied the cache since.
        _status.value.file?.takeIf { it.exists() }?.let { ready.trySend(it); return }
        _status.update { it.copy(progress = 0f, problem = null, file = null) }
        val stopping = job
        job = scope.launch(Dispatchers.IO) {
            stopping?.join()
            try {
                val file = fetch(r)
                log.add("update", "downloaded ${file.name}")
                _status.update { it.copy(progress = null, file = file.takeIf { _ -> it.available?.version == r.version }) }
                ready.trySend(file)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.add("update", "download failed: ${e.message?.take(120)}")
                _status.update { it.copy(progress = null, problem = if (e is Damaged) UpdateProblem.DAMAGED else UpdateProblem.DOWNLOAD) }
            }
        }
    }

    /** Stops the download; the next one goes on from here. */
    fun cancel() {
        job?.cancel()
        // The download itself may still wait for the network for some seconds.
        _status.update { it.copy(progress = null) }
    }

    private class Damaged(message: String) : IOException(message)

    private suspend fun fetch(r: Release): File {
        val name = Releases.fileFor(r, abis)
        val file = File(dir, name)
        val part = File(dir, "$name.part")
        dir.mkdirs()
        // What is left of older versions.
        dir.listFiles()?.forEach { if (it != part && it != file) it.delete() }
        val expected = retrying { Releases.parseSums(Http.getText(source.file(r, Releases.SUMS)))[name] }
            ?: throw IOException("no checksum for $name")
        if (file.exists() && sha256(file) == expected) return file
        retrying(progress = { part.length() }) {
            val coroutine = currentCoroutineContext()
            Http.download(source.file(r, name), part) { done, total ->
                coroutine.ensureActive()
                if (total > 0) _status.update { it.copy(progress = (done.toFloat() / total).coerceIn(0f, 1f)) }
            }
        }
        if (sha256(part) != expected) {
            part.delete()
            throw Damaged("checksum of $name does not match")
        }
        if (!part.renameTo(file)) throw IOException("cannot store $name")
        return file
    }

    /** Mobile networks drop: a few more tries, as many as it takes while [progress] grows. */
    private suspend fun <T> retrying(progress: () -> Long = { 0 }, step: suspend () -> T): T {
        var failures = 0
        while (true) {
            val before = progress()
            try {
                return step()
            } catch (e: IOException) {
                failures = if (progress() > before) 1 else failures + 1
                if (failures >= TRIES) throw e
                delay(RETRY_PAUSE_MS * failures)
            }
        }
    }

    private fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        const val CHECK_EVERY_MS = 12 * 3_600_000L
        const val RETRY_MS = 30 * 60_000L
        private const val TRIES = 4
        private const val RETRY_PAUSE_MS = 2_000L
        private const val QUICK_NS = 5_000_000_000L

        private fun defaultSource(): Releases.Source = BuildConfig.UPDATE_HOST.let {
            if (it.isEmpty()) Releases.GITHUB else Releases.Source(api = "$it/api", page = "$it/releases")
        }
    }
}
