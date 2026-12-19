package io.github.rgoogoonani.wgclient.core

object TestData {
    const val PRIV = "l6AF6TpgsTpfcVRFCz7gppdeLUGLnZtSCGyBlKXMI9c="
    const val PUB = "q0qofYF+0JYtYRLqbZCa/GGIYQbLvpUfFr9DmJlx82o="
    const val PSK = "Th0rauZovt8LR3ge3oRuE1+lzeODFD9EwWAqpmgu2UQ="
    const val PUB2 = "5M+pkVYBTssCq4Nh+stGGCiYmqUntvMmjq/Qjkz8HMI="
    const val HPK = "K3WHZQamkndIgXUo44ZtnK+hFUI82OEFmcaZIC8glZk="

    val plainWg = """
        [Interface]
        PrivateKey = $PRIV
        Address = 10.66.66.2/32, fd42:42:42::2/128
        DNS = 1.1.1.1, 2606:4700:4700::1111
        MTU = 1420

        [Peer]
        PublicKey = $PUB
        PresharedKey = $PSK
        Endpoint = vpn.example.com:51820
        AllowedIPs = 0.0.0.0/0, ::/0
        PersistentKeepalive = 25
    """.trimIndent()

    /** Typical AmneziaWG 1.0 config as exported by the Amnezia app. */
    val awg10 = """
        [Interface]
        Address = 10.8.1.3/32
        DNS = 1.1.1.1, 1.0.0.1
        PrivateKey = $PRIV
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
        PresharedKey = $PSK
        AllowedIPs = 0.0.0.0/0, ::/0
        Endpoint = 203.0.113.7:39812
        PersistentKeepalive = 25
    """.trimIndent()

    /** AmneziaWG 1.5 style (I-packets, legacy J/Itime keys and a <c> tag). */
    val awg15 = """
        [Interface]
        PrivateKey = $PRIV
        Address = 10.8.1.4/32
        DNS = 8.8.8.8
        Jc = 5
        Jmin = 10
        Jmax = 50
        S1 = 0
        S2 = 0
        H1 = 1
        H2 = 2
        H3 = 3
        H4 = 4
        I1 = <b 0xc700000001><r 16><c><t>
        I2 = <r 40>
        J1 = <r 10>
        Itime = 120

        [Peer]
        PublicKey = $PUB
        AllowedIPs = 0.0.0.0/0
        Endpoint = [2001:db8::7]:443
    """.trimIndent()

    val awg20 = """
        [Interface]
        PrivateKey = $PRIV
        Address = 10.8.1.5/24
        Jc = 6
        Jmin = 64
        Jmax = 256
        S1 = 31
        S2 = 67
        S3 = 19
        S4 = 7
        H1 = 100000-200000
        H2 = 300000 - 400000
        H3 = 500000-600000
        H4 = 700000-800000
        I1 = <b 0xc70000000108ce1bc8fd1b5e6c7e><r 16><t><rc 8><rd 4>

        [Peer]
        PublicKey = $PUB
        AllowedIPs = 0.0.0.0/0
        Endpoint = 198.51.100.4:51820
        PersistentKeepalive = 20-30
    """.trimIndent()

    val awg31 = """
        [Interface]
        PrivateKey = $PRIV
        Address = 10.8.1.6/32
        DNS = 10.8.1.1
        Jc = 3
        Jmin = 64
        Jmax = 128
        S1 = 24
        S2 = 40
        S3 = 16
        S4 = 12
        H1 = 1000000-1999999
        H2 = 2000000-2999999
        H3 = 3000000-3999999
        H4 = 4000000-4999999
        HeaderProtectionKey = $HPK
        ContentPaddingAddition = 0-32
        RekeyAfterTime = 110-130
        KeepaliveTimeout = 9-11
        MaxHandshakeAttempts = 18-20
        RandomTrailers = on
        DisableCookies = true

        [Peer]
        PublicKey = $PUB
        AllowedIPs = 0.0.0.0/0
        Endpoint = 192.0.2.10:443
    """.trimIndent()

    const val CA = "-----BEGIN CERTIFICATE-----\nMIIBszCCAVmgAwIBAgIUQ\n-----END CERTIFICATE-----\n"
    const val TA = "-----BEGIN OpenVPN Static key V1-----\n0123456789abcdef\n-----END OpenVPN Static key V1-----\n"

    val ovpnInline = listOf(
        "client", "dev tun", "proto udp", "remote vpn1.example.com 1194", "remote 198.51.100.20 443 tcp",
        "resolv-retry infinite", "nobind", "persist-key", "persist-tun", "remote-cert-tls server",
        "cipher AES-256-GCM", "auth SHA256", "verb 5", "script-security 2", "up /etc/openvpn/update-resolv-conf",
        "down /etc/openvpn/update-resolv-conf", "block-outside-dns", "auth-user-pass",
        "<ca>", CA.trim(), "</ca>", "<tls-crypt>", TA.trim(), "</tls-crypt>",
    ).joinToString("\n", postfix = "\n")

    val ovpnFiles = """
        client
        dev tun
        proto udp
        remote 203.0.113.50 1194
        ca ca.crt
        cert "client.crt"
        key keys/client.key
        tls-auth ta.key 1
        comp-lzo
        cipher BF-CBC
        auth-user-pass login.txt
    """.trimIndent()
}
