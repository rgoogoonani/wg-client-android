package io.github.rgoogoonani.wgclient

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Sample configs for app tests (keys are throwaway test keys). */
object Fixtures {
    private const val PRIV = "l6AF6TpgsTpfcVRFCz7gppdeLUGLnZtSCGyBlKXMI9c="
    private const val PUB = "q0qofYF+0JYtYRLqbZCa/GGIYQbLvpUfFr9DmJlx82o="

    fun wg(endpoint: String = "203.0.113.7:51820", address: String = "10.66.66.2/32") = """
        [Interface]
        PrivateKey = $PRIV
        Address = $address
        DNS = 1.1.1.1

        [Peer]
        PublicKey = $PUB
        Endpoint = $endpoint
        AllowedIPs = 0.0.0.0/0, ::/0
        PersistentKeepalive = 25
    """.trimIndent()

    fun awg(endpoint: String = "198.51.100.9:39812") = """
        [Interface]
        PrivateKey = $PRIV
        Address = 10.8.1.3/32
        DNS = 1.1.1.1
        Jc = 4
        Jmin = 40
        Jmax = 70
        S1 = 52
        S2 = 16
        H1 = 1234567891
        H2 = 1234567892
        H3 = 1234567893
        H4 = 1234567894

        [Peer]
        PublicKey = $PUB
        AllowedIPs = 0.0.0.0/0
        Endpoint = $endpoint
    """.trimIndent()

    val ovpn = """
        client
        dev tun
        proto udp
        remote 192.0.2.44 1194
        auth-user-pass
        <ca>
        -----BEGIN CERTIFICATE-----
        MIIBszCCAVmgAwIBAgIUQ0FURVNUQ0FURVNUQ0FURVNUQ0EwCgYIKoZIzj0EAwIw
        -----END CERTIFICATE-----
        </ca>
    """.trimIndent()

    fun zip(vararg files: Pair<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            files.forEach { (name, text) ->
                z.putNextEntry(ZipEntry(name))
                z.write(text.toByteArray())
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }
}
