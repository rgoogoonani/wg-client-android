package io.github.rgoogoonani.wgclient.engine.ovpn

import android.net.LocalServerSocket
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.ParcelFileDescriptor
import android.system.Os
import io.github.rgoogoonani.wgclient.core.config.ovpn.OvpnManagement
import io.github.rgoogoonani.wgclient.core.config.ovpn.OvpnManagement.Event
import io.github.rgoogoonani.wgclient.core.config.ovpn.OvpnProfile
import io.github.rgoogoonani.wgclient.core.net.IpAddress
import io.github.rgoogoonani.wgclient.engine.EngineError
import io.github.rgoogoonani.wgclient.engine.EngineException
import io.github.rgoogoonani.wgclient.engine.EngineState
import io.github.rgoogoonani.wgclient.engine.Traffic
import io.github.rgoogoonani.wgclient.engine.TunHost
import io.github.rgoogoonani.wgclient.core.vpn.TunSpec
import io.github.rgoogoonani.wgclient.engine.TunnelEngine
import java.io.File
import java.io.FileDescriptor
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * OpenVPN 2.7 (built with TARGET_ANDROID) as a child process. The app is the
 * management server: OpenVPN connects to our unix socket, asks for every
 * socket to be protected (PROTECTFD), announces addresses/routes/DNS and
 * receives the tun fd over SCM_RIGHTS (OPENTUN).
 */
class OpenVpnEngine(
    private val executable: File,
    private val workDir: File,
    private val profile: OvpnProfile,
    private val username: String?,
    private val password: String?,
    private val guiVersion: String,
) : TunnelEngine {

    private val spec = OvpnManagement.TunSpecBuilder()
    private var lastFingerprint: String? = null
    private var hasTun = false

    /** How often each server was asked for: the next try takes its next address. */
    private val tries = HashMap<String, Int>()

    @Volatile private var process: Process? = null
    @Volatile private var server: LocalServerSocket? = null
    @Volatile private var client: LocalSocket? = null
    @Volatile private var out: OutputStream? = null
    @Volatile private var stopping = false
    @Volatile private var rx = 0L
    @Volatile private var tx = 0L
    @Volatile private var connectedAt = 0L

    /** The server's reason for refusing the login, until it is clear what OpenVPN makes of it. */
    @Volatile private var loginRejected: String? = null

    @Volatile
    override var serverAddresses: List<IpAddress> = emptyList()
        private set

    override fun start(host: TunHost, onState: (EngineState) -> Unit) {
        if (!executable.canExecute()) throw EngineException(EngineError.ENGINE_MISSING, executable.path)
        if (profile.needsUserPass && (username.isNullOrEmpty() || password == null)) {
            throw EngineException(EngineError.NEEDS_CREDENTIALS)
        }
        workDir.mkdirs()
        val sockFile = File(workDir, "mgmt.sock").apply { delete() }
        val confFile = File(workDir, "client.conf")
        confFile.writeText(OvpnManagement.runtimeConfig(profile, sockFile.absolutePath, guiVersion))
        confFile.setReadable(false, false)
        confFile.setReadable(true, true)

        val listener = LocalSocket()
        listener.bind(LocalSocketAddress(sockFile.absolutePath, LocalSocketAddress.Namespace.FILESYSTEM))
        val srv = LocalServerSocket(listener.fileDescriptor)
        server = srv

        val p = ProcessBuilder(executable.absolutePath, "--config", confFile.absolutePath)
            .directory(workDir)
            .redirectErrorStream(true)
            // Before Android 13 apps have no TMPDIR, and OpenVPN refuses to start without its default, /tmp.
            .apply { environment()["TMPDIR"] = workDir.absolutePath }
            .start()
        process = p
        val ready = CountDownLatch(1)
        var startError: EngineException? = null
        val optionsError = AtomicReference<String>()
        val stdout = thread(name = "ovpn-stdout", isDaemon = true) {
            runCatching {
                p.inputStream.bufferedReader().forEachLine {
                    // Once it is connected, the management interface sends the same lines.
                    if (client == null) host.log("openvpn: $it")
                    if ("Options error: " in it) optionsError.compareAndSet(null, it.substringAfter("Options error: "))
                }
            }
        }

        // The first failure tells the most: what follows is only the end of the process.
        val failed = AtomicBoolean()
        fun fail(e: EngineException) {
            if (!stopping && failed.compareAndSet(false, true)) onState(EngineState.Failed(e.error, e.message))
        }

        val management = thread(name = "ovpn-mgmt", isDaemon = true) {
            try {
                val sock = srv.accept()
                client = sock
                out = sock.outputStream
                OvpnManagement.STARTUP_COMMANDS.forEach { send(it) }
                ready.countDown()
                val reader = sock.inputStream.bufferedReader()
                while (!stopping) {
                    val line = reader.readLine() ?: break
                    handle(sock, line, host, onState)
                }
            } catch (e: IOException) {
                if (!stopping && startError == null) startError = EngineException(EngineError.ENGINE_CRASHED, e.message)
            } catch (e: EngineException) {
                fail(e)
            } finally {
                ready.countDown()
            }
        }

        thread(name = "ovpn-exit", isDaemon = true) {
            val code = runCatching { p.waitFor() }.getOrDefault(-1)
            stdout.join(500)
            // The reason, such as a wrong password, may be among the last lines still to be read.
            if (client != null) management.join(LAST_WORDS_MS)
            runCatching { server?.close() }
            val error = optionsError.get()?.let { EngineException(EngineError.CONFIG, it) }
                ?: loginRejected?.let { EngineException(EngineError.AUTH, it) }
                ?: EngineException(EngineError.ENGINE_CRASHED, "exit $code")
            if (client == null) startError = error // Not started yet: start() reports it.
            ready.countDown()
            fail(error)
        }

        if (!ready.await(15, TimeUnit.SECONDS) || client == null) {
            stop()
            throw startError ?: EngineException(EngineError.ENGINE_CRASHED, "management connection timed out")
        }
        onState(EngineState.Connecting)
    }

    /** Fails silently when OpenVPN is gone: what it said before is still there to read, and its exit is noticed. */
    private fun send(cmd: String) {
        val o = out ?: return
        runCatching {
            synchronized(o) {
                o.write((cmd + "\n").toByteArray())
                o.flush()
            }
        }
    }

    private fun handle(sock: LocalSocket, line: String, host: TunHost, onState: (EngineState) -> Unit) {
        when (val e = OvpnManagement.parse(line)) {
            is Event.NeedUserPass -> {
                val user = username ?: throw EngineException(EngineError.NEEDS_CREDENTIALS)
                val pass = password ?: throw EngineException(EngineError.NEEDS_CREDENTIALS)
                send(OvpnManagement.cmdUsername("Auth", user))
                send(OvpnManagement.cmdPassword("Auth", pass))
            }
            Event.NeedPrivateKeyPassword -> {
                send(OvpnManagement.cmdPassword("Private Key", password ?: throw EngineException(EngineError.NEEDS_CREDENTIALS)))
            }
            is Event.PasswordFailed -> {
                // Not final for the login: after an expired session token or a server that is busy
                // OpenVPN tries again by itself, and it exits when the password is wrong.
                if (e.type != "Auth") throw EngineException(EngineError.AUTH, e.reason)
                loginRejected = e.reason.orEmpty()
            }
            is Event.NeedOk -> onNeedOk(sock, e, host)
            // OpenVPN waits here before every reconnect, not only at the start.
            is Event.Hold -> send("hold release")
            // Names are looked up by the app outside the tunnel: when OpenVPN reconnects, its
            // own lookup would go into the tunnel that is down.
            is Event.Remote -> {
                val addresses = if (IpAddress.parse(e.host) != null) emptyList() else host.resolve(e.host)
                val n = tries.merge(e.host, 1, Int::plus)!! - 1
                send(OvpnManagement.cmdRemote(addresses.getOrNull(n % addresses.size.coerceAtLeast(1)), e.port))
            }
            is Event.State -> {
                when (e.name) {
                    "CONNECTED" -> {
                        loginRejected = null
                        connectedAt = System.currentTimeMillis()
                        e.remoteIp?.let { IpAddress.parse(it) }?.let { serverAddresses = listOf(it) }
                        onState(EngineState.Connected)
                    }
                    "RECONNECTING" -> {
                        loginRejected = null
                        onState(EngineState.Reconnecting(e.description))
                    }
                    "RESOLVE", "TCP_CONNECT", "WAIT", "AUTH", "GET_CONFIG", "ASSIGN_IP", "ADD_ROUTES" -> Unit
                    "EXITING" -> if (!stopping && (loginRejected != null || e.description.contains("auth", ignoreCase = true))) {
                        throw EngineException(EngineError.AUTH, loginRejected?.ifEmpty { null } ?: e.description)
                    }
                }
            }
            is Event.ByteCount -> {
                rx = e.bytesIn
                tx = e.bytesOut
            }
            is Event.Log -> host.log("openvpn ${e.level}: ${e.message}")
            is Event.Fatal -> throw EngineException(EngineError.CONFIG, e.message)
            else -> Unit
        }
    }

    private fun onNeedOk(sock: LocalSocket, e: Event.NeedOk, host: TunHost) {
        when (e.type) {
            "PROTECTFD" -> {
                val fds: Array<FileDescriptor>? = sock.ancillaryFileDescriptors
                fds?.forEach { fd ->
                    val dup = ParcelFileDescriptor.dup(fd)
                    if (!host.protect(dup.fd)) host.log("openvpn: could not protect socket")
                    dup.close()
                    runCatching { Os.close(fd) }
                }
                send(OvpnManagement.cmdNeedOk("PROTECTFD", "ok"))
            }
            "PERSIST_TUN_ACTION" -> {
                val same = hasTun && lastFingerprint == spec.fingerprint()
                send(OvpnManagement.cmdNeedOk("PERSIST_TUN_ACTION", if (same) "NOACTION" else "OPEN_BEFORE_CLOSE"))
            }
            "OPENTUN" -> {
                val tun = TunSpec(
                    addresses = spec.addresses.toList(),
                    dns = spec.dnsServers.toList(),
                    searchDomains = spec.searchDomains.toList(),
                    mtu = spec.mtu,
                    routes = spec.routes.toList(),
                    serverAddresses = serverAddresses,
                )
                val pfd = host.openTun(tun)
                if (pfd == null) {
                    send(OvpnManagement.cmdNeedOk("OPENTUN", "cancel"))
                    throw EngineException(EngineError.PERMISSION)
                }
                sock.setFileDescriptorsForSend(arrayOf(pfd.fileDescriptor))
                send(OvpnManagement.cmdNeedOk("OPENTUN", "ok"))
                sock.setFileDescriptorsForSend(null)
                pfd.close()
                hasTun = true
                lastFingerprint = spec.fingerprint()
                spec.reset()
            }
            else -> {
                if (!spec.apply(e.type, e.message)) host.log("openvpn: ignored ${e.type} ${e.message}")
                send(OvpnManagement.cmdNeedOk(e.type, "ok"))
            }
        }
    }

    override fun stop() {
        stopping = true
        send("signal SIGTERM")
        val p = process
        if (p != null && !p.waitFor(3, TimeUnit.SECONDS)) p.destroy()
        runCatching { client?.close() }
        runCatching { server?.close() }
        process = null
    }

    override fun traffic(): Traffic? = if (process == null) null else Traffic(rx, tx, connectedAt)

    override fun networkChanged() {
        send("network-change")
    }

    private companion object {
        /** How long the rest of the management connection may take to read once the process is gone. */
        const val LAST_WORDS_MS = 2_000L
    }
}
