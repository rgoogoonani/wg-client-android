package io.github.rgoogoonani.wgclient.util

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/** In-memory log (app + engines) for the Logs screen and "export logs". Never holds keys. */
class LogStore(private val capacity: Int = 3000) {
    private val lines = ArrayDeque<String>(capacity)
    private val _version = MutableStateFlow(0L)
    val version: StateFlow<Long> = _version.asStateFlow()
    private val fmt = DateTimeFormatter.ofPattern("HH:mm:ss")

    fun add(tag: String, message: String) {
        val line = "${LocalTime.now().format(fmt)} $tag ${redact(message)}"
        Log.i("GreenPing", line)
        synchronized(lines) {
            if (lines.size == capacity) lines.removeFirst()
            lines.addLast(line)
        }
        _version.value++
    }

    fun snapshot(): List<String> = synchronized(lines) { lines.toList() }

    fun clear() {
        synchronized(lines) { lines.clear() }
        _version.value++
    }

    companion object {
        private val SECRET = Regex("(?i)(private_?key|preshared_?key|password|header_protection_key)\\s*[=:]\\s*\\S+")

        /** Defensive: strip anything that looks like a secret before it is stored. */
        fun redact(s: String): String = SECRET.replace(s) { m -> m.groupValues[1] + "=<hidden>" }
    }
}
