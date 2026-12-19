package io.github.rgoogoonani.wgclient.engine.awg

import io.github.rgoogoonani.wgclient.core.engine.EngineJson
import io.github.rgoogoonani.wgclient.core.engine.MeasureRequest
import io.github.rgoogoonani.wgclient.core.engine.MeasureResponse
import io.github.rgoogoonani.wgclient.core.engine.ProbeRequest
import io.github.rgoogoonani.wgclient.core.engine.ProbeResult
import io.github.rgoogoonani.wgclient.core.engine.SampleRequest
import io.github.rgoogoonani.wgclient.core.engine.SampleResult

/**
 * JNI surface of libawg (Go: amneziawg-go v3 + measurement tools). The
 * natives are registered by JNI_OnLoad; method names and signatures must
 * match native/awg/jni.c.
 */
object AwgNative {
    /** Excludes a socket from the VPN; set by the running VpnService. */
    @Volatile
    var protector: ((Int) -> Boolean)? = null

    val loaded: Boolean by lazy { runCatching { System.loadLibrary("awg") }.isSuccess }

    /** Called by Go threads (through JNI) for every engine/probe socket. */
    @JvmStatic
    fun protect(fd: Int): Boolean = protector?.invoke(fd) ?: true

    @JvmStatic external fun turnOn(name: String, tunFd: Int, settings: String): Int
    @JvmStatic external fun turnOff(handle: Int)
    @JvmStatic external fun turnOffAll()
    @JvmStatic external fun getSocketV4(handle: Int): Int
    @JvmStatic external fun getSocketV6(handle: Int): Int
    @JvmStatic external fun bindUpdate(handle: Int): Int
    @JvmStatic external fun setVerbose(verbose: Boolean)
    @JvmStatic external fun getConfigBytes(handle: Int): ByteArray?
    @JvmStatic external fun setConfig(handle: Int, settings: String): Int
    @JvmStatic external fun versionBytes(): ByteArray?
    @JvmStatic external fun lastErrorBytes(): ByteArray?
    @JvmStatic external fun drainLogBytes(afterSeq: Long): ByteArray?
    @JvmStatic external fun probeBytes(request: String): ByteArray?
    @JvmStatic external fun probeFdBytes(fd: Int, request: String): ByteArray?
    @JvmStatic external fun measureBytes(request: String): ByteArray?
    @JvmStatic external fun sampleBytes(request: String): ByteArray?

    private fun ByteArray?.text() = this?.toString(Charsets.UTF_8).orEmpty()

    fun version(): String = if (loaded) versionBytes().text() else ""
    fun lastError(): String = lastErrorBytes().text()
    fun config(handle: Int): String? = getConfigBytes(handle)?.toString(Charsets.UTF_8)

    /** Engine log lines after [afterSeq]; returns the new last sequence number and the lines. */
    fun drainLog(afterSeq: Long): Pair<Long, List<String>> {
        val text = drainLogBytes(afterSeq).text()
        val seq = text.substringBefore('\n').toLongOrNull() ?: afterSeq
        val lines = text.substringAfter('\n', "").lines().filter { it.isNotBlank() }
        return seq to lines
    }

    private val json = EngineJson.json

    /** Brings up a throwaway userspace tunnel and measures through it (blocking). */
    fun probe(req: ProbeRequest): ProbeResult = if (!loaded) ProbeResult(error = "engine missing", errorKind = "config") else
        decode(probeBytes(json.encodeToString(ProbeRequest.serializer(), req)).text(), ProbeResult.serializer())
            ?: ProbeResult(error = "engine", errorKind = "config")

    /** Measures through another engine whose tun end is [fd] (consumed). */
    fun probeFd(fd: Int, req: ProbeRequest): ProbeResult = if (!loaded) ProbeResult(error = "engine missing", errorKind = "config") else
        decode(probeFdBytes(fd, json.encodeToString(ProbeRequest.serializer(), req)).text(), ProbeResult.serializer())
            ?: ProbeResult(error = "engine", errorKind = "config")

    fun measure(req: MeasureRequest): MeasureResponse = if (!loaded) MeasureResponse(error = "engine missing") else
        decode(measureBytes(json.encodeToString(MeasureRequest.serializer(), req)).text(), MeasureResponse.serializer())
            ?: MeasureResponse(error = "engine")

    fun sample(req: SampleRequest): SampleResult = if (!loaded) SampleResult(error = "engine missing") else
        decode(sampleBytes(json.encodeToString(SampleRequest.serializer(), req)).text(), SampleResult.serializer())
            ?: SampleResult(error = "engine")

    private fun <T> decode(text: String, s: kotlinx.serialization.KSerializer<T>): T? =
        runCatching { json.decodeFromString(s, text) }.getOrNull()
}
