// Command testserver runs a throwaway AmneziaWG server for the app's JVM
// integration tests. It prints a client config (wg-quick format) on stdout,
// then serves until stdin is closed. Inside the tunnel, 10.9.0.1 answers
// ICMP echo, HTTP on TCP 80 and a UDP echo beacon on 7770.
package main

import (
	"crypto/rand"
	"encoding/base64"
	"encoding/hex"
	"flag"
	"fmt"
	"io"
	"log"
	"net"
	"net/http"
	"net/netip"
	"os"

	"github.com/amnezia-vpn/amneziawg-go/v3/conn"
	"github.com/amnezia-vpn/amneziawg-go/v3/device"
	"github.com/amnezia-vpn/amneziawg-go/v3/tun/netstack"
	"golang.org/x/crypto/curve25519"
)

type preset struct{ uapi, quick string }

var presets = map[string]preset{
	"wg": {},
	"awg1": {
		uapi:  "jc=4\njmin=40\njmax=70\ns1=52\ns2=16\nh1=1234567\nh2=2345678\nh3=3456789\nh4=4567890\n",
		quick: "Jc = 4\nJmin = 40\nJmax = 70\nS1 = 52\nS2 = 16\nH1 = 1234567\nH2 = 2345678\nH3 = 3456789\nH4 = 4567890\n",
	},
	"awg2": {
		uapi: "jc=5\njmin=10\njmax=50\ns1=31\ns2=67\ns3=19\ns4=7\nh1=100000-200000\nh2=300000-400000\nh3=500000-600000\nh4=700000-800000\n" +
			"i1=<b 0xc70000000108ce1bc8fd1b5e6c7e><r 16><t>\n",
		quick: "Jc = 5\nJmin = 10\nJmax = 50\nS1 = 31\nS2 = 67\nS3 = 19\nS4 = 7\nH1 = 100000-200000\nH2 = 300000-400000\nH3 = 500000-600000\nH4 = 700000-800000\n" +
			"I1 = <b 0xc70000000108ce1bc8fd1b5e6c7e><r 16><t>\n",
	},
}

func key() (priv, pub [32]byte) {
	if _, err := rand.Read(priv[:]); err != nil {
		log.Fatal(err)
	}
	priv[0] &= 248
	priv[31] = (priv[31] & 127) | 64
	p, err := curve25519.X25519(priv[:], curve25519.Basepoint)
	if err != nil {
		log.Fatal(err)
	}
	copy(pub[:], p)
	return
}

func main() {
	kind := flag.String("preset", "awg1", "wg, awg1 or awg2")
	flag.Parse()
	p, ok := presets[*kind]
	if !ok {
		log.Fatalf("unknown preset %q", *kind)
	}
	sPriv, sPub := key()
	cPriv, cPub := key()

	udp, err := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	if err != nil {
		log.Fatal(err)
	}
	port := udp.LocalAddr().(*net.UDPAddr).Port
	udp.Close()

	tunDev, tnet, err := netstack.CreateNetTUN([]netip.Addr{netip.MustParseAddr("10.9.0.1")}, nil, 1420)
	if err != nil {
		log.Fatal(err)
	}
	dev := device.NewDevice(tunDev, conn.NewDefaultBind(), device.NewLogger(device.LogLevelError, "server: "))
	defer dev.Close()
	cfg := fmt.Sprintf("private_key=%s\nlisten_port=%d\n%spublic_key=%s\nallowed_ip=10.9.0.2/32\n",
		hex.EncodeToString(sPriv[:]), port, p.uapi, hex.EncodeToString(cPub[:]))
	if err := dev.IpcSet(cfg); err != nil {
		log.Fatal(err)
	}
	if err := dev.Up(); err != nil {
		log.Fatal(err)
	}

	ln, err := tnet.ListenTCP(&net.TCPAddr{IP: net.IPv4(10, 9, 0, 1), Port: 80})
	if err != nil {
		log.Fatal(err)
	}
	go http.Serve(ln, http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/generate_204" {
			w.WriteHeader(http.StatusNoContent)
			return
		}
		io.WriteString(w, "hello through awg")
	}))
	uc, err := tnet.ListenUDP(&net.UDPAddr{IP: net.IPv4(10, 9, 0, 1), Port: 7770})
	if err != nil {
		log.Fatal(err)
	}
	go func() {
		buf := make([]byte, 1500)
		for {
			n, from, err := uc.ReadFrom(buf)
			if err != nil {
				return
			}
			uc.WriteTo(buf[:n], from)
		}
	}()

	b64 := base64.StdEncoding.EncodeToString
	fmt.Printf("[Interface]\nPrivateKey = %s\nAddress = 10.9.0.2/32\nDNS = 10.9.0.1\n%s\n[Peer]\nPublicKey = %s\nEndpoint = 127.0.0.1:%d\nAllowedIPs = 0.0.0.0/0\n",
		b64(cPriv[:]), p.quick, b64(sPub[:]), port)
	fmt.Println("# ready")
	os.Stdout.Sync()
	io.Copy(io.Discard, os.Stdin)
}
