package awgcore

import (
	"context"
	"crypto/rand"
	"encoding/hex"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/netip"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"golang.org/x/sys/unix"

	"github.com/amnezia-vpn/amneziawg-go/v3/conn"
	"github.com/amnezia-vpn/amneziawg-go/v3/device"
	"github.com/amnezia-vpn/amneziawg-go/v3/tun/netstack"
	"golang.org/x/crypto/curve25519"
)

type keyPair struct{ priv, pub string }

func genKey(t *testing.T) keyPair {
	t.Helper()
	var sk [32]byte
	if _, err := rand.Read(sk[:]); err != nil {
		t.Fatal(err)
	}
	sk[0] &= 248
	sk[31] = (sk[31] & 127) | 64
	pk, err := curve25519.X25519(sk[:], curve25519.Basepoint)
	if err != nil {
		t.Fatal(err)
	}
	return keyPair{hex.EncodeToString(sk[:]), hex.EncodeToString(pk)}
}

func freeUDPPort(t *testing.T) int {
	t.Helper()
	c, err := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()
	return c.LocalAddr().(*net.UDPAddr).Port
}

// startServer runs an AmneziaWG "server" on a netstack TUN with an HTTP
// server on 10.9.0.1:80 inside the tunnel.
func startServer(t *testing.T, awg string, server, client keyPair) (port int) {
	t.Helper()
	port = freeUDPPort(t)
	tunDev, tnet, err := netstack.CreateNetTUN([]netip.Addr{netip.MustParseAddr("10.9.0.1")}, nil, 1420)
	if err != nil {
		t.Fatal(err)
	}
	dev := device.NewDevice(tunDev, conn.NewDefaultBind(), NewLogger("server"))
	t.Cleanup(dev.Close)
	cfg := fmt.Sprintf("private_key=%s\nlisten_port=%d\n%spublic_key=%s\nallowed_ip=10.9.0.2/32\n",
		server.priv, port, awg, client.pub)
	if err := dev.IpcSet(cfg); err != nil {
		t.Fatalf("server IpcSet: %v\n%s", err, cfg)
	}
	if err := dev.Up(); err != nil {
		t.Fatal(err)
	}
	ln, err := tnet.ListenTCP(&net.TCPAddr{IP: net.IPv4(10, 9, 0, 1), Port: 80})
	if err != nil {
		t.Fatal(err)
	}
	// UDP beacon like Amazon GameLift's: answers every datagram.
	uc, err := tnet.ListenUDP(&net.UDPAddr{IP: net.IPv4(10, 9, 0, 1), Port: 7770})
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { uc.Close() })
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
	srv := &http.Server{Handler: http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/generate_204" {
			w.WriteHeader(http.StatusNoContent)
			return
		}
		io.WriteString(w, "hello through awg")
	})}
	go srv.Serve(ln)
	t.Cleanup(func() { srv.Close() })
	return port
}

func clientSettings(awg string, client, server keyPair, port int) string {
	return fmt.Sprintf("private_key=%s\n%sreplace_peers=true\npublic_key=%s\nendpoint=127.0.0.1:%d\npersistent_keepalive_interval=25\nreplace_allowed_ips=true\nallowed_ip=0.0.0.0/0\n",
		client.priv, awg, server.pub, port)
}

func randHex(t *testing.T, n int) string {
	b := make([]byte, n)
	rand.Read(b)
	return hex.EncodeToString(b)
}

var variants = []struct {
	name string
	awg  func(t *testing.T) string
}{
	{"plain-wireguard", func(t *testing.T) string { return "" }},
	{"awg-1.0", func(t *testing.T) string {
		return "jc=4\njmin=40\njmax=70\ns1=52\ns2=16\nh1=1234567\nh2=2345678\nh3=3456789\nh4=4567890\n"
	}},
	{"awg-2.0", func(t *testing.T) string {
		return "jc=5\njmin=10\njmax=50\ns1=31\ns2=67\ns3=19\ns4=7\n" +
			"h1=100000-200000\nh2=300000-400000\nh3=500000-600000\nh4=700000-800000\n" +
			"i1=<b 0xc70000000108ce1bc8fd1b5e6c7e><r 16><t><rc 8><rd 4>\ni2=<r 40>\n"
	}},
	{"awg-3.1", func(t *testing.T) string {
		return "jc=3\njmin=64\njmax=128\ns1=24\ns2=40\ns3=16\ns4=12\n" +
			"h1=1000000-1999999\nh2=2000000-2999999\nh3=3000000-3999999\nh4=4000000-4999999\n" +
			"i1=<b 0x0102030405><r 32>\n" +
			"header_protection_key=" + randHex(t, 32) + "\n" +
			"content_padding_addition=0-32\nrandom_trailers=true\ndisable_cookies=true\n" +
			"rekey_after_time=110-130\nkeepalive_timeout=9-11\nmax_handshake_attempts=18-20\n"
	}},
}

func TestTunnelEndToEnd(t *testing.T) {
	for _, v := range variants {
		t.Run(v.name, func(t *testing.T) {
			server, client := genKey(t), genKey(t)
			awg := v.awg(t)
			port := startServer(t, awg, server, client)

			tunDev, tnet, err := netstack.CreateNetTUN([]netip.Addr{netip.MustParseAddr("10.9.0.2")}, nil, 1420)
			if err != nil {
				t.Fatal(err)
			}
			h, err := TurnOn("test-"+v.name, tunDev, nil, clientSettings(awg, client, server, port))
			if err != nil {
				t.Fatal(err)
			}
			defer TurnOff(h)

			httpc := &http.Client{Timeout: 10 * time.Second, Transport: &http.Transport{
				DialContext: func(ctx context.Context, network, addr string) (net.Conn, error) {
					return tnet.DialContext(ctx, network, addr)
				}}}
			resp, err := httpc.Get("http://10.9.0.1/")
			if err != nil {
				t.Fatalf("GET through tunnel: %v\nlog:\n%s", err, tailLog())
			}
			body, _ := io.ReadAll(resp.Body)
			resp.Body.Close()
			if string(body) != "hello through awg" {
				t.Fatalf("unexpected body %q", body)
			}

			dump, err := GetConfig(h)
			if err != nil {
				t.Fatal(err)
			}
			stats := ParseStats(dump)
			if len(stats) != 1 {
				t.Fatalf("want 1 peer, got %d", len(stats))
			}
			if stats[0].RxBytes == 0 || stats[0].TxBytes == 0 || stats[0].LastHandshakeSec == 0 {
				t.Fatalf("counters not updated: %+v", stats[0])
			}
			v4, _, err := SocketFds(h)
			if err != nil || v4 < 0 {
				t.Fatalf("socket fd: %d %v", v4, err)
			}
			if err := BindUpdate(h); err != nil {
				t.Fatalf("BindUpdate: %v", err)
			}
		})
	}
}

func TestProbe(t *testing.T) {
	for _, v := range variants {
		t.Run(v.name, func(t *testing.T) {
			server, client := genKey(t), genKey(t)
			awg := v.awg(t)
			port := startServer(t, awg, server, client)
			res := Probe(ProbeRequest{
				Settings:  clientSettings(awg, client, server, port),
				Addresses: []string{"10.9.0.2/32"},
				DNS:       []string{"10.9.0.1"},
				URL:       "http://10.9.0.1/generate_204",
				TimeoutMs: 8000,
			})
			if !res.OK {
				t.Fatalf("probe failed: %+v\n%s", res, tailLog())
			}
			if res.HandshakeMs < 0 || res.DelayMs < 0 {
				t.Fatalf("bad timings %+v", res)
			}
		})
	}
}

func TestProbeMismatchedObfuscationFails(t *testing.T) {
	server, client := genKey(t), genKey(t)
	port := startServer(t, "s1=52\ns2=16\nh1=11\nh2=22\nh3=33\nh4=44\n", server, client)
	// Client without the obfuscation must not be able to talk to the server.
	res := Probe(ProbeRequest{
		Settings:  clientSettings("", client, server, port),
		Addresses: []string{"10.9.0.2"},
		URL:       "http://10.9.0.1/generate_204",
		TimeoutMs: 2500,
	})
	if res.OK || res.ErrorKind != "handshake" {
		t.Fatalf("expected handshake failure, got %+v", res)
	}
}

func TestProbeBadConfig(t *testing.T) {
	res := Probe(ProbeRequest{Settings: "private_key=zz\n", Addresses: []string{"10.0.0.2"}})
	if res.OK || res.ErrorKind != "config" {
		t.Fatalf("expected config error, got %+v", res)
	}
	if out := ProbeJSON("{not json"); !strings.Contains(out, `"errorKind":"config"`) {
		t.Fatalf("unexpected %s", out)
	}
}

func TestTurnOnRejectsInvalidSettings(t *testing.T) {
	tunDev, _, err := netstack.CreateNetTUN([]netip.Addr{netip.MustParseAddr("10.9.0.2")}, nil, 1420)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := TurnOn("bad", tunDev, nil, "j1=<r 2>\n"); err == nil {
		t.Fatal("expected error for key removed in AWG v3")
	}
	if _, err := GetConfig(12345); err != ErrNoSuchTunnel {
		t.Fatalf("expected ErrNoSuchTunnel, got %v", err)
	}
	TurnOff(12345) // must not panic
}

func TestDrainLog(t *testing.T) {
	_, last := DrainLog(0)
	Logf("I", "t", "hello %d", 42)
	lines, newLast := DrainLog(last)
	if !strings.Contains(lines, "hello 42") || newLast <= last {
		t.Fatalf("drain: %q %d %d", lines, last, newLast)
	}
	lines, _ = DrainLog(newLast)
	if lines != "" {
		t.Fatalf("expected nothing new, got %q", lines)
	}
	for i := 0; i < logCapacity+10; i++ {
		Logf("D", "t", "spam %d", i)
	}
	lines, _ = DrainLog(0)
	if n := strings.Count(lines, "\n"); n != logCapacity {
		t.Fatalf("ring buffer should keep %d lines, has %d", logCapacity, n)
	}
}

// TestGoldenUAPI applies every UAPI file produced by the Kotlin converter
// tests (testdata/uapi at the repo root) to a real device, so the Kotlin
// side can never emit keys or formats the engine rejects.
func TestGoldenUAPI(t *testing.T) {
	files, _ := filepath.Glob("../../../testdata/uapi/*.uapi")
	if len(files) == 0 {
		t.Skip("no golden UAPI files")
	}
	for _, f := range files {
		t.Run(filepath.Base(f), func(t *testing.T) {
			b, err := os.ReadFile(f)
			if err != nil {
				t.Fatal(err)
			}
			tunDev, _, err := netstack.CreateNetTUN([]netip.Addr{netip.MustParseAddr("10.9.0.2")}, nil, 1420)
			if err != nil {
				t.Fatal(err)
			}
			dev := device.NewDevice(tunDev, conn.NewDefaultBind(), NewLogger("golden"))
			defer dev.Close()
			if err := dev.IpcSet(string(b)); err != nil {
				t.Fatalf("engine rejected %s: %v\n%s", f, err, b)
			}
		})
	}
}

func tailLog() string {
	all, _ := DrainLog(0)
	lines := strings.Split(all, "\n")
	if len(lines) > 40 {
		lines = lines[len(lines)-40:]
	}
	return strings.Join(lines, "\n")
}

func TestProbeMeasuresTargets(t *testing.T) {
	server, client := genKey(t), genKey(t)
	awg := variants[2].awg(t)
	port := startServer(t, awg, server, client)
	res := Probe(ProbeRequest{
		Settings:  clientSettings(awg, client, server, port),
		Addresses: []string{"10.9.0.2/32"},
		DNS:       []string{"10.9.0.1"},
		TimeoutMs: 10000,
		Targets: []Target{
			{Host: "10.9.0.1", TCPPorts: []int{81, 80}, ICMP: true},
			{Host: "10.9.0.1", TCPPorts: []int{80}, ICMP: false},
			{Host: "10.9.0.77", TCPPorts: []int{80}, ICMP: true, UDPEcho: 7770},
			{Host: "10.9.0.1", UDPEcho: 7770, ICMP: true},
			{Host: "10.9.0.1", TCPPorts: []int{81}},
		},
		Options: MeasureOptions{ICMPCount: 5, UDPCount: 4, TCPCount: 3, TimeoutMs: 700},
	})
	if !res.OK || len(res.Targets) != 5 {
		t.Fatalf("probe: %+v", res)
	}
	a, b, c := res.Targets[0], res.Targets[1], res.Targets[2]
	if d := res.Targets[3]; d.Method != "udp" || d.UDP == nil || d.UDP.Received < 3 || d.ScoreMs < 0 {
		t.Fatalf("udp beacon target: %+v udp=%+v", d, d.UDP)
	}
	if e := res.Targets[4]; e.Method != "tcp" || !e.TCPRefused || e.ScoreMs < 0 {
		t.Fatalf("closed port must still give an RST round trip: %+v tcp=%+v", e, e.TCP)
	}
	if a.ICMP == nil || a.ICMP.Received < 3 || a.Method != "icmp" || a.ScoreMs < 0 {
		t.Fatalf("icmp target: %+v icmp=%+v", a, a.ICMP)
	}
	if a.TCP == nil || a.TCPPort != 80 || a.TCP.Received != 3 || a.TCPRefused {
		t.Fatalf("tcp fallback port: %+v tcp=%+v", a, a.TCP)
	}
	if b.Method != "tcp" || b.ScoreMs < 0 {
		t.Fatalf("tcp-only target: %+v", b)
	}
	if c.ScoreMs != -1 || c.Error == "" || c.UDP == nil || c.UDP.Received != 0 {
		t.Fatalf("unreachable target should fail: %+v", c)
	}
	if res.DelayMs != -1 {
		t.Fatalf("no URL given, delay must be -1, got %d", res.DelayMs)
	}
}

func TestProbeOverPacketFd(t *testing.T) {
	fds, err := unix.Socketpair(unix.AF_UNIX, unix.SOCK_DGRAM, 0)
	if err != nil {
		t.Fatal(err)
	}
	// "Engine" side: a netstack server wired to fds[0].
	srvTun, srvNet, err := netstack.CreateNetTUN([]netip.Addr{netip.MustParseAddr("10.9.0.1")}, nil, 1400)
	if err != nil {
		t.Fatal(err)
	}
	stop := make(chan struct{})
	defer close(stop)
	go pumpFromFd(fds[0], srvTun, stop)
	go pumpToFd(fds[0], srvTun, stop)
	ln, err := srvNet.ListenTCP(&net.TCPAddr{IP: net.IPv4(10, 9, 0, 1), Port: 80})
	if err != nil {
		t.Fatal(err)
	}
	srv := &http.Server{Handler: http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { w.WriteHeader(204) })}
	go srv.Serve(ln)
	defer srv.Close()

	res := ProbeOverPacketFd(fds[1], ProbeRequest{
		Addresses: []string{"10.9.0.2/24"},
		URL:       "http://10.9.0.1/generate_204",
		TimeoutMs: 8000,
		Targets:   []Target{{Host: "10.9.0.1", TCPPorts: []int{80}, ICMP: true}},
		Options:   MeasureOptions{ICMPCount: 3, TCPCount: 2, TimeoutMs: 700},
	})
	if !res.OK || res.DelayMs < 0 || len(res.Targets) != 1 || res.Targets[0].ScoreMs < 0 {
		t.Fatalf("fd probe failed: %+v %+v", res, res.Targets)
	}
}

func TestMeasureSystemLocalTCP(t *testing.T) {
	ln, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()
	go func() {
		for {
			c, err := ln.Accept()
			if err != nil {
				return
			}
			c.Close()
		}
	}()
	port := ln.Addr().(*net.TCPAddr).Port
	out := MeasureSystem([]Target{{Host: "127.0.0.1", TCPPorts: []int{port}, ICMP: true}}, MeasureOptions{ICMPCount: 3, TCPCount: 3, TimeoutMs: 500})
	r := out[0]
	if r.TCP == nil || r.TCP.Received != 3 || r.ScoreMs < 0 {
		t.Fatalf("system measure: %+v tcp=%+v icmp=%+v", r, r.TCP, r.ICMP)
	}
	t.Logf("system measure: %s icmp=%+v", r, r.ICMP)
}

func TestMeasureSystemUDPEcho(t *testing.T) {
	uc, err := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	if err != nil {
		t.Fatal(err)
	}
	defer uc.Close()
	go func() {
		buf := make([]byte, 1500)
		for i := 0; ; i++ {
			n, from, err := uc.ReadFromUDP(buf)
			if err != nil {
				return
			}
			if i == 1 {
				continue // drop one: loss must show up
			}
			uc.WriteToUDP([]byte("pong-"+string(buf[:n])), from) // beacon with its own payload
		}
	}()
	port := uc.LocalAddr().(*net.UDPAddr).Port
	r := MeasureSystem([]Target{{Host: "127.0.0.1", UDPEcho: port}}, MeasureOptions{UDPCount: 5, TimeoutMs: 400})[0]
	if r.Method != "udp" || r.UDP == nil || r.UDP.Received != 4 || r.UDP.LossPct != 20 {
		t.Fatalf("udp: %+v udp=%+v", r, r.UDP)
	}
}

func TestProtectCalledForEverySocket(t *testing.T) {
	var mu sync.Mutex
	var got []int
	Protect = func(fd int) bool { mu.Lock(); got = append(got, fd); mu.Unlock(); return true }
	defer func() { Protect = nil }()
	server, client := genKey(t), genKey(t)
	port := startServer(t, "", server, client)
	tunDev, _, err := netstack.CreateNetTUN([]netip.Addr{netip.MustParseAddr("10.9.0.2")}, nil, 1420)
	if err != nil {
		t.Fatal(err)
	}
	h, err := TurnOn("protect", tunDev, nil, clientSettings("", client, server, port))
	if err != nil {
		t.Fatal(err)
	}
	defer TurnOff(h)
	mu.Lock()
	first := len(got)
	mu.Unlock()
	if first == 0 {
		t.Fatal("protect not called on start")
	}
	if err := BindUpdate(h); err != nil {
		t.Fatal(err)
	}
	mu.Lock()
	defer mu.Unlock()
	if len(got) <= first {
		t.Fatal("protect not called again after rebind")
	}
}

func TestSampleMethodsAndBypassProtect(t *testing.T) {
	var mu sync.Mutex
	protected := 0
	Protect = func(fd int) bool { mu.Lock(); protected++; mu.Unlock(); return true }
	defer func() { Protect = nil }()

	ln, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	go func() {
		for {
			c, err := ln.Accept()
			if err != nil {
				return
			}
			c.Close()
		}
	}()
	open := ln.Addr().(*net.TCPAddr).Port
	uc, err := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	if err != nil {
		t.Fatal(err)
	}
	defer uc.Close()
	go func() {
		buf := make([]byte, 1500)
		for {
			n, from, err := uc.ReadFromUDP(buf)
			if err != nil {
				return
			}
			uc.WriteToUDP(buf[:n], from)
		}
	}()
	// A port with nobody listening: closed after the listener goes away.
	tmp, _ := net.Listen("tcp4", "127.0.0.1:0")
	closed := tmp.Addr().(*net.TCPAddr).Port
	tmp.Close()
	ln2 := ln
	defer ln2.Close()

	if r := Sample(SampleRequest{Host: "127.0.0.1", Method: "tcp", Port: open, BypassVPN: true, TimeoutMs: 500}); r.RttMs < 0 || r.Refused {
		t.Fatalf("tcp open: %+v", r)
	}
	if r := Sample(SampleRequest{Host: "127.0.0.1", Method: "tcp", Port: closed, BypassVPN: true, TimeoutMs: 500}); r.RttMs < 0 || !r.Refused {
		t.Fatalf("tcp closed must give an RST sample: %+v", r)
	}
	if r := Sample(SampleRequest{Host: "127.0.0.1", Method: "udp", Port: uc.LocalAddr().(*net.UDPAddr).Port, BypassVPN: true, TimeoutMs: 500, Seq: 7}); r.RttMs < 0 {
		t.Fatalf("udp: %+v", r)
	}
	// ICMP ping sockets may be disabled (net.ipv4.ping_group_range); the
	// socket must still be protected before any packet is sent.
	r := Sample(SampleRequest{Host: "127.0.0.1", Method: "icmp", BypassVPN: true, TimeoutMs: 500, Seq: 1})
	t.Logf("icmp sample: %+v", r)
	mu.Lock()
	got := protected
	mu.Unlock()
	if got < 3 {
		t.Fatalf("expected every bypass socket protected, got %d", got)
	}
	Protect = func(int) bool { return false }
	if r := Sample(SampleRequest{Host: "127.0.0.1", Method: "tcp", Port: open, BypassVPN: true, TimeoutMs: 500}); r.RttMs >= 0 {
		t.Fatalf("unprotectable socket must not be used: %+v", r)
	}
	if r := Sample(SampleRequest{Host: "127.0.0.1", Method: "tcp", Port: open, BypassVPN: false, TimeoutMs: 500}); r.RttMs < 0 {
		t.Fatalf("system sample must not need protect: %+v", r)
	}
}

// Without PersistentKeepalive and without any traffic the tunnel must still
// shake hands, or connecting on an idle phone looks like a dead server.
func TestHandshakeWithoutTraffic(t *testing.T) {
	server, client := genKey(t), genKey(t)
	port := startServer(t, "", server, client)
	tunDev, _, err := netstack.CreateNetTUN([]netip.Addr{netip.MustParseAddr("10.9.0.2")}, nil, 1280)
	if err != nil {
		t.Fatal(err)
	}
	settings := strings.Replace(clientSettings("", client, server, port), "persistent_keepalive_interval=25\n", "", 1)
	h, err := TurnOn("idle", tunDev, nil, settings)
	if err != nil {
		t.Fatal(err)
	}
	defer TurnOff(h)
	stats := func() PeerStats {
		dump, err := GetConfig(h)
		if err != nil {
			t.Fatal(err)
		}
		return ParseStats(dump)[0]
	}
	for end := time.Now().Add(3 * time.Second); stats().LastHandshakeSec == 0; time.Sleep(20 * time.Millisecond) {
		if time.Now().After(end) {
			t.Fatal("no handshake without traffic")
		}
	}
	// An idle tunnel to a living server is not a dead one.
	if dump, _ := GetConfig(h); !strings.HasSuffix(dump, "unanswered_handshakes=0\n") {
		t.Fatalf("unexpected end of the dump: %q", dump[max(0, len(dump)-60):])
	}
	// After a network change the server must hear from the new socket.
	before := stats().TxBytes
	if err := BindUpdate(h); err != nil {
		t.Fatal(err)
	}
	for end := time.Now().Add(3 * time.Second); stats().TxBytes == before; time.Sleep(20 * time.Millisecond) {
		if time.Now().After(end) {
			t.Fatal("nothing sent after the network change")
		}
	}
}

// A server that does not answer shows up as handshakes without a response.
func TestUnansweredHandshakes(t *testing.T) {
	server, client := genKey(t), genKey(t)
	silent, err := net.ListenPacket("udp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer silent.Close()
	tunDev, _, err := netstack.CreateNetTUN([]netip.Addr{netip.MustParseAddr("10.9.0.2")}, nil, 1280)
	if err != nil {
		t.Fatal(err)
	}
	h, err := TurnOn("dead", tunDev, nil, clientSettings("", client, server, silent.LocalAddr().(*net.UDPAddr).Port))
	if err != nil {
		t.Fatal(err)
	}
	defer TurnOff(h)
	for end := time.Now().Add(9 * time.Second); ; time.Sleep(50 * time.Millisecond) {
		dump, err := GetConfig(h)
		if err != nil {
			t.Fatal(err)
		}
		if strings.HasSuffix(dump, "unanswered_handshakes=1\n") {
			break
		}
		if time.Now().After(end) {
			t.Fatal("the unanswered handshake was not counted")
		}
	}
	if err := BindUpdate(h); err != nil {
		t.Fatal(err)
	}
	if dump, _ := GetConfig(h); !strings.HasSuffix(dump, "unanswered_handshakes=0\n") {
		t.Fatal("a new network starts from zero")
	}
}

// When only the way to the server is blocked, the server keeps asking for a
// handshake and never hears the answer.
func TestServerThatHearsNothing(t *testing.T) {
	server, client := genKey(t), genKey(t)
	listen := func() net.PacketConn {
		c, err := net.ListenPacket("udp4", "127.0.0.1:0")
		if err != nil {
			t.Fatal(err)
		}
		t.Cleanup(func() { c.Close() })
		return c
	}
	// The two sides talk through these; what the client sends is dropped while blocked.
	atServer, atClient := listen(), listen()
	clientAddr := &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1), Port: freeUDPPort(t)}
	var serverAddr atomic.Pointer[net.UDPAddr]
	var blocked atomic.Bool
	blocked.Store(true)
	go func() {
		buf := make([]byte, 2000)
		for {
			n, from, err := atServer.ReadFrom(buf)
			if err != nil {
				return
			}
			serverAddr.Store(from.(*net.UDPAddr))
			atClient.WriteTo(buf[:n], clientAddr)
		}
	}()
	go func() {
		buf := make([]byte, 2000)
		for {
			n, _, err := atClient.ReadFrom(buf)
			if err != nil {
				return
			}
			if to := serverAddr.Load(); to != nil && !blocked.Load() {
				atServer.WriteTo(buf[:n], to)
			}
		}
	}()
	start := func(name, ip, settings string) int32 {
		tunDev, _, err := netstack.CreateNetTUN([]netip.Addr{netip.MustParseAddr(ip)}, nil, 1280)
		if err != nil {
			t.Fatal(err)
		}
		h, err := TurnOn(name, tunDev, nil, settings)
		if err != nil {
			t.Fatal(err)
		}
		t.Cleanup(func() { TurnOff(h) })
		return h
	}
	// The client has no endpoint, so every handshake is the server's.
	h := start("client", "10.9.0.2", fmt.Sprintf("private_key=%s\nlisten_port=%d\nreplace_peers=true\npublic_key=%s\nallowed_ip=0.0.0.0/0\n",
		client.priv, clientAddr.Port, server.pub))
	start("server", "10.9.0.1", clientSettings("", server, client, atServer.LocalAddr().(*net.UDPAddr).Port))
	await := func(what string, seconds int, ok func(dump string) bool) {
		t.Helper()
		for end := time.Now().Add(time.Duration(seconds) * time.Second); ; time.Sleep(50 * time.Millisecond) {
			dump, err := GetConfig(h)
			if err != nil {
				t.Fatal(err)
			}
			if ok(dump) {
				return
			}
			if time.Now().After(end) {
				t.Fatalf("%s:\n%s", what, dump)
			}
		}
	}
	await("the server's second attempt was not counted", 9, func(dump string) bool {
		return strings.HasSuffix(dump, "unanswered_handshakes=2\n")
	})
	blocked.Store(false)
	await("a handshake that succeeds starts from zero", 9, func(dump string) bool {
		return ParseStats(dump)[0].LastHandshakeSec > 0 && strings.HasSuffix(dump, "unanswered_handshakes=0\n")
	})
}
