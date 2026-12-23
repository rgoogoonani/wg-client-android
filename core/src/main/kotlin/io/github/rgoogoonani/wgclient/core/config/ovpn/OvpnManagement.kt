package io.github.rgoogoonani.wgclient.core.config.ovpn

import io.github.rgoogoonani.wgclient.core.net.IpAddress
import io.github.rgoogoonani.wgclient.core.net.IpNetwork
import java.util.Base64

/**
 * Platform independent part of the OpenVPN management protocol as used with
 * an OpenVPN built for Android (TARGET_ANDROID). The Android layer owns the
 * unix socket and file descriptor passing; everything else lives here so it
 * can be unit tested.
 */
object OvpnManagement {

    sealed class Event {
        data class Info(val text: String) : Event()
        data class Hold(val text: String) : Event()
        /** OpenVPN is about to connect to this server and waits for a `remote` answer. */
        data class Remote(val host: String, val port: String, val proto: String) : Event()
        /** username/password requested; [staticChallenge] is the prompt for 2FA, if any. */
        data class NeedUserPass(val staticChallenge: String?, val echoResponse: Boolean) : Event()
        data object NeedPrivateKeyPassword : Event()
        data class PasswordFailed(val type: String, val reason: String?) : Event()
        data class NeedOk(val type: String, val message: String) : Event()
        data class State(val name: String, val description: String, val localIp: String?, val remoteIp: String?) : Event()
        data class ByteCount(val bytesIn: Long, val bytesOut: Long) : Event()
        data class Log(val level: Char, val message: String) : Event()
        data class Fatal(val message: String) : Event()
        data class Result(val success: Boolean, val message: String) : Event()
        data class Other(val line: String) : Event()
    }

    fun parse(line: String): Event {
        val l = line.trimEnd('\r', '\n')
        when {
            l.startsWith(">INFO:") -> return Event.Info(l.substring(6))
            l.startsWith(">HOLD:") -> return Event.Hold(l.substring(6))
            l.startsWith(">REMOTE:") -> {
                val p = l.substring(8).split(',')
                return Event.Remote(p[0], p.getOrElse(1) { "" }, p.getOrElse(2) { "" })
            }
            l.startsWith(">BYTECOUNT:") -> {
                val p = l.substring(11).split(',')
                return Event.ByteCount(p.getOrNull(0)?.toLongOrNull() ?: 0, p.getOrNull(1)?.toLongOrNull() ?: 0)
            }
            l.startsWith(">STATE:") -> {
                // >STATE:time,name,desc,local_ip,remote_ip,remote_port,local_addr,local_port,local_ipv6
                val p = l.substring(7).split(',')
                return Event.State(
                    name = p.getOrElse(1) { "" },
                    description = p.getOrElse(2) { "" },
                    localIp = p.getOrNull(3)?.takeIf { it.isNotEmpty() },
                    remoteIp = p.getOrNull(4)?.takeIf { it.isNotEmpty() },
                )
            }
            l.startsWith(">LOG:") -> {
                // >LOG:time,flags,message
                val p = l.substring(5).split(',', limit = 3)
                val flags = p.getOrElse(1) { "I" }
                return Event.Log(flags.firstOrNull() ?: 'I', p.getOrElse(2) { "" })
            }
            l.startsWith(">FATAL:") -> return Event.Fatal(l.substring(7))
            l.startsWith(">NEED-OK:") -> {
                // >NEED-OK:Need 'IFCONFIG' confirmation MSG:10.8.0.6 255.255.255.0 1500 subnet
                val type = Regex("Need '([^']+)'").find(l)?.groupValues?.get(1) ?: ""
                val msg = l.substringAfter("MSG:", "")
                return Event.NeedOk(type, msg)
            }
            l.startsWith(">PASSWORD:") -> {
                val body = l.substring(10)
                if (body.startsWith("Verification Failed")) {
                    val type = Regex("'([^']+)'").find(body)?.groupValues?.get(1) ?: "Auth"
                    val reason = Regex("\\['(.*)']").find(body)?.groupValues?.get(1)
                    return Event.PasswordFailed(type, reason)
                }
                if (body.startsWith("Need 'Private Key'")) return Event.NeedPrivateKeyPassword
                if (body.startsWith("Need 'Auth'") || body.startsWith("Need 'HTTP Proxy'")) {
                    // Static challenge: "... SC:<flags>,<prompt>" (flag bit 0 = echo).
                    val sc = body.substringAfter(" SC:", "")
                    if (sc.isNotEmpty()) {
                        val flags = sc.substringBefore(',').toIntOrNull() ?: 0
                        return Event.NeedUserPass(sc.substringAfter(','), echoResponse = flags and 1 == 1)
                    }
                    return Event.NeedUserPass(null, false)
                }
                return Event.Other(l)
            }
            l.startsWith("SUCCESS:") -> return Event.Result(true, l.substring(8).trim())
            l.startsWith("ERROR:") -> return Event.Result(false, l.substring(6).trim())
        }
        return Event.Other(l)
    }

    /** Escapes a value for a management command argument. */
    fun quoteArg(value: String): String =
        "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    fun cmdUsername(type: String, user: String) = "username ${quoteArg(type)} ${quoteArg(user)}"
    fun cmdPassword(type: String, pass: String) = "password ${quoteArg(type)} ${quoteArg(pass)}"

    /** Password field for a static challenge response (SCRV1 format). */
    fun staticChallengePassword(password: String, response: String): String {
        val enc = Base64.getEncoder()
        return "SCRV1:" + enc.encodeToString(password.toByteArray()) + ":" + enc.encodeToString(response.toByteArray())
    }

    fun cmdNeedOk(type: String, answer: String) = "needok ${quoteArg(type)} $answer"

    /** Answers a [Event.Remote]: connect to [address] instead of looking the name up, or as it is when null. */
    fun cmdRemote(address: IpAddress?, port: String) = if (address == null) "remote ACCEPT" else "remote MOD $address $port"

    /** Startup commands issued once the management connection is up. */
    val STARTUP_COMMANDS = listOf("version 5", "log on all", "state on", "bytecount 1", "hold release")

    /** With several servers, how long to try each one (OpenVPN's own default is 2 minutes). */
    const val SECONDS_PER_REMOTE = 8

    /**
     * Appends the runtime directives that hand control to the app.
     * [socketPath] is the unix socket the app listens on.
     */
    fun runtimeConfig(profile: OvpnProfile, socketPath: String, guiVersion: String): String = buildString {
        // First, because <connection> blocks only inherit what stands before them.
        if (profile.remotes.size > 1 && !profile.hasConnectTimeout) append("connect-timeout $SECONDS_PER_REMOTE\n")
        append(profile.text)
        if (!endsWith("\n")) append('\n')
        append("# --- added by Green Ping Client ---\n")
        append("management ").append(OvpnParser.quote(socketPath)).append(" unix\n")
        append("management-client\n")
        append("management-query-passwords\n")
        append("management-hold\n")
        if (!profile.usesProxy) append("management-query-remote\n")
        append("ifconfig-nowarn\n")
        append("setenv IV_GUI_VER ").append(OvpnParser.quote(guiVersion)).append('\n')
    }

    /** Collects the tun parameters announced before OPENTUN. */
    class TunSpecBuilder {
        val addresses = ArrayList<IpNetwork>()
        val routes = ArrayList<IpNetwork>()
        val dnsServers = ArrayList<IpAddress>()
        val searchDomains = ArrayList<String>()
        var mtu: Int = 1500
            private set
        var httpProxy: String? = null
            private set

        /** Applies a NEED-OK message. Returns false if it could not be understood. */
        fun apply(type: String, msg: String): Boolean {
            val parts = msg.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            return when (type) {
                "IFCONFIG" -> {
                    // local remote_or_netmask mtu topology
                    val local = parts.getOrNull(0) ?: return false
                    val second = parts.getOrNull(1) ?: return false
                    parts.getOrNull(2)?.toIntOrNull()?.let { mtu = it }
                    val topology = parts.getOrNull(3) ?: "subnet"
                    val net = when (topology) {
                        "subnet" -> IpNetwork.fromNetmask(local, second)
                        "net30" -> IpAddress.parse(local)?.let { IpNetwork(it, 30) }
                        else -> IpAddress.parse(local)?.let { IpNetwork(it, 32) }
                    } ?: return false
                    addresses += net
                    if (topology == "p2p") IpAddress.parse(second)?.let { routes += IpNetwork(it, 32) }
                    true
                }
                "IFCONFIG6" -> {
                    val net = IpNetwork.parse(parts.getOrNull(0) ?: return false) ?: return false
                    addresses += net
                    parts.getOrNull(1)?.toIntOrNull()?.let { mtu = it }
                    true
                }
                "ROUTE" -> {
                    val net = IpNetwork.fromNetmask(parts.getOrNull(0) ?: return false, parts.getOrNull(1) ?: return false)
                        ?: return false
                    routes += net.canonical()
                    true
                }
                "ROUTE6" -> {
                    val net = IpNetwork.parse(parts.getOrNull(0) ?: return false) ?: return false
                    routes += net.canonical()
                    true
                }
                "DNSSERVER", "DNS6SERVER" -> {
                    val ip = IpAddress.parse(parts.getOrNull(0) ?: return false) ?: return false
                    if (ip !in dnsServers) dnsServers += ip
                    true
                }
                "DNSDOMAIN" -> {
                    parts.forEach { if (it !in searchDomains) searchDomains += it }
                    true
                }
                "HTTPPROXY" -> {
                    httpProxy = msg.trim()
                    true
                }
                else -> false
            }
        }

        fun reset() {
            addresses.clear(); routes.clear(); dnsServers.clear(); searchDomains.clear(); mtu = 1500; httpProxy = null
        }

        /** A stable fingerprint to answer PERSIST_TUN_ACTION (NOACTION if unchanged). */
        fun fingerprint(): String = listOf(addresses, routes, dnsServers, searchDomains, mtu).joinToString("|")
    }
}
