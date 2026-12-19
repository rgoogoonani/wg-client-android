package io.github.rgoogoonani.wgclient.core.engine

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** JSON shapes exchanged with the native engine (libawg), mirrored from Go. */
object EngineJson {
    val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        encodeDefaults = false
    }
}

@Serializable
data class MeasureTarget(
    val host: String,
    val tcpPorts: List<Int> = emptyList(),
    val icmp: Boolean = false,
    val udpEcho: Int = 0,
)

@Serializable
data class MeasureOptions(
    val icmpCount: Int = 5,
    val udpCount: Int = 5,
    val tcpCount: Int = 3,
    val timeoutMs: Int = 2000,
)

@Serializable
data class RttStats(
    val sent: Int = 0,
    val received: Int = 0,
    val minMs: Double = 0.0,
    val medianMs: Double = 0.0,
    val avgMs: Double = 0.0,
    val maxMs: Double = 0.0,
    val jitterMs: Double = 0.0,
    val lossPct: Double = 0.0,
)

@Serializable
data class TargetResult(
    val host: String,
    val address: String? = null,
    val icmp: RttStats? = null,
    val tcp: RttStats? = null,
    val tcpPort: Int = 0,
    val tcpRefused: Boolean = false,
    val udp: RttStats? = null,
    val scoreMs: Double = -1.0,
    val method: String? = null,
    val error: String? = null,
) {
    val reachable: Boolean get() = scoreMs >= 0

    /** Stats of the method that produced [scoreMs]. */
    val chosen: RttStats?
        get() = when (method) {
            "udp" -> udp
            "icmp" -> icmp
            "tcp" -> tcp
            else -> null
        }
}

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class ProbeRequest(
    val settings: String = "",
    val addresses: List<String> = emptyList(),
    val dns: List<String> = emptyList(),
    val mtu: Int = 1280,
    val url: String = "",
    val timeoutMs: Int = 8000,
    val targets: List<MeasureTarget> = emptyList(),
    @EncodeDefault val options: MeasureOptions = MeasureOptions(),
)

@Serializable
data class ProbeResult(
    val ok: Boolean = false,
    val handshakeMs: Long = -1,
    val delayMs: Long = -1,
    val error: String? = null,
    val errorKind: String? = null,
    val targets: List<TargetResult> = emptyList(),
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class MeasureRequest(
    val targets: List<MeasureTarget>,
    @EncodeDefault val options: MeasureOptions = MeasureOptions(),
    val bypassVpn: Boolean = false,
)

@Serializable
data class MeasureResponse(val targets: List<TargetResult> = emptyList(), val error: String? = null)

@Serializable
data class SampleRequest(
    val host: String,
    val method: String,
    val port: Int = 0,
    val bypassVpn: Boolean = false,
    val timeoutMs: Int = 1000,
    val seq: Int = 0,
)

@Serializable
data class SampleResult(val rttMs: Double = -1.0, val refused: Boolean = false, val error: String? = null) {
    val ok: Boolean get() = rttMs >= 0
}
