package awgcore

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/netip"
	"os"
	"strings"
	"time"

	"golang.org/x/sys/unix"

	"github.com/amnezia-vpn/amneziawg-go/v3/device"
	"github.com/amnezia-vpn/amneziawg-go/v3/tun"
	"github.com/amnezia-vpn/amneziawg-go/v3/tun/netstack"
)

// ProbeRequest describes a test of one config without touching the system
// VPN: a throw-away userspace tunnel (gVisor netstack) is created, the
// handshake is awaited, then an HTTP "real delay" request and/or latency
// measurements to targets (e.g. game servers) are run through it.
type ProbeRequest struct {
	Settings  string         `json:"settings"`  // UAPI set string (AWG probes)
	Addresses []string       `json:"addresses"` // interface addresses (CIDR or plain)
	DNS       []string       `json:"dns"`
	MTU       int            `json:"mtu"`
	URL       string         `json:"url"` // optional HTTP delay test
	TimeoutMs int            `json:"timeoutMs"`
	Targets   []Target       `json:"targets,omitempty"`
	Options   MeasureOptions `json:"options"`
}

// ProbeResult is returned as JSON to the app.
type ProbeResult struct {
	OK          bool           `json:"ok"`
	HandshakeMs int64          `json:"handshakeMs"`
	DelayMs     int64          `json:"delayMs"`
	Error       string         `json:"error,omitempty"`
	ErrorKind   string         `json:"errorKind,omitempty"` // config | handshake | dns | http
	Targets     []TargetResult `json:"targets,omitempty"`
}

func parseNet(req *ProbeRequest) (local, dns []netip.Addr, err error) {
	if req.TimeoutMs <= 0 {
		req.TimeoutMs = 8000
	}
	if req.MTU <= 0 {
		req.MTU = 1280
	}
	for _, a := range req.Addresses {
		a = strings.TrimSpace(a)
		if a == "" {
			continue
		}
		if p, err := netip.ParsePrefix(a); err == nil {
			local = append(local, p.Addr())
		} else if ip, err := netip.ParseAddr(a); err == nil {
			local = append(local, ip)
		} else {
			return nil, nil, errors.New("bad address " + a)
		}
	}
	if len(local) == 0 {
		return nil, nil, errors.New("no interface address")
	}
	for _, d := range req.DNS {
		if ip, err := netip.ParseAddr(strings.TrimSpace(d)); err == nil {
			dns = append(dns, ip)
		}
	}
	if len(dns) == 0 {
		dns = []netip.Addr{netip.MustParseAddr("1.1.1.1")}
	}
	return local, dns, nil
}

// Probe runs an AmneziaWG probe and never panics; errors are in the result.
func Probe(req ProbeRequest) (res ProbeResult) {
	defer func() {
		if r := recover(); r != nil {
			res = ProbeResult{Error: fmt.Sprint(r), ErrorKind: "config"}
		}
	}()
	local, dns, err := parseNet(&req)
	if err != nil {
		return ProbeResult{Error: err.Error(), ErrorKind: "config"}
	}
	tunDev, tnet, err := netstack.CreateNetTUN(local, dns, req.MTU)
	if err != nil {
		return ProbeResult{Error: err.Error(), ErrorKind: "config"}
	}
	dev := device.NewDevice(tunDev, NewBind(), NewLogger("probe"))
	defer dev.Close()
	if err := dev.IpcSet(req.Settings); err != nil {
		return ProbeResult{Error: err.Error(), ErrorKind: "config"}
	}
	start := time.Now()
	if err := dev.Up(); err != nil {
		return ProbeResult{Error: err.Error(), ErrorKind: "config"}
	}
	ctx, cancel := context.WithTimeout(context.Background(), req.budget())
	defer cancel()

	// Any packet into the tunnel starts the handshake: send a tiny UDP
	// datagram to the first DNS server and wait for the handshake.
	if c, err := tnet.DialUDPAddrPort(netip.AddrPort{}, netip.AddrPortFrom(dns[0], 53)); err == nil {
		c.Write([]byte{0})
		c.Close()
	}
	handshakeMs := int64(-1)
	for ctx.Err() == nil {
		if dump, err := dev.IpcGet(); err == nil {
			for _, p := range ParseStats(dump) {
				if p.LastHandshakeSec != 0 {
					handshakeMs = time.Since(start).Milliseconds()
				}
			}
		}
		if handshakeMs >= 0 {
			break
		}
		sleepCtx(ctx, 15*time.Millisecond)
	}
	if handshakeMs < 0 {
		return ProbeResult{Error: "no handshake from server", ErrorKind: "handshake"}
	}
	res = runOverNet(ctx, tunnelNet{tnet, local}, req)
	res.HandshakeMs = handshakeMs
	return res
}

// runOverNet performs the HTTP delay test and target measurements.
func runOverNet(ctx context.Context, tn tunnelNet, req ProbeRequest) ProbeResult {
	tnet := tn.tnet
	res := ProbeResult{OK: true, HandshakeMs: -1, DelayMs: -1}
	if req.URL == "" && len(req.Targets) == 0 {
		req.URL = "http://cp.cloudflare.com/generate_204"
	}
	if req.URL != "" {
		client := &http.Client{
			Transport: &http.Transport{
				DialContext: func(ctx context.Context, network, addr string) (net.Conn, error) {
					return tnet.DialContext(ctx, network, addr)
				},
				DisableKeepAlives: true,
			},
			CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse },
		}
		get := func() error {
			r, err := http.NewRequestWithContext(ctx, http.MethodGet, req.URL, nil)
			if err != nil {
				return err
			}
			r.Header.Set("User-Agent", "GreenPingClient-Probe/1.0")
			resp, err := client.Do(r)
			if err != nil {
				return err
			}
			io.Copy(io.Discard, io.LimitReader(resp.Body, 64<<10))
			resp.Body.Close()
			return nil
		}
		// Warm-up resolves DNS; the second request is the measured one.
		if err := get(); err != nil {
			kind := "http"
			var dnsErr *net.DNSError
			if errors.As(err, &dnsErr) || strings.Contains(err.Error(), "lookup") {
				kind = "dns"
			}
			res.OK, res.Error, res.ErrorKind = false, err.Error(), kind
		} else {
			t0 := time.Now()
			if err := get(); err != nil {
				res.OK, res.Error, res.ErrorKind = false, err.Error(), "http"
			} else {
				res.DelayMs = time.Since(t0).Milliseconds()
			}
		}
	}
	if len(req.Targets) > 0 {
		res.Targets = measureAll(ctx, tn, req.Targets, req.Options)
	}
	return res
}

// budget is the whole probe deadline: connect + delay test, plus one
// measurement round when targets are given.
func (req ProbeRequest) budget() time.Duration {
	d := time.Duration(req.TimeoutMs) * time.Millisecond
	if len(req.Targets) > 0 {
		o := req.Options
		o.defaults()
		d += measureBudget(o)
	}
	return d
}

// ProbeOverPacketFd measures through another engine (OpenVPN): fd is one end
// of a datagram socketpair whose other end the engine uses as its tun
// device. Packets are pumped between the fd and a userspace netstack.
func ProbeOverPacketFd(fd int, req ProbeRequest) (res ProbeResult) {
	file := os.NewFile(uintptr(fd), "probe-tun")
	defer file.Close()
	defer func() {
		if r := recover(); r != nil {
			res = ProbeResult{Error: fmt.Sprint(r), ErrorKind: "config"}
		}
	}()
	local, dns, err := parseNet(&req)
	if err != nil {
		return ProbeResult{Error: err.Error(), ErrorKind: "config"}
	}
	tunDev, tnet, err := netstack.CreateNetTUN(local, dns, req.MTU)
	if err != nil {
		return ProbeResult{Error: err.Error(), ErrorKind: "config"}
	}
	defer tunDev.Close()
	ctx, cancel := context.WithTimeout(context.Background(), req.budget())
	defer cancel()
	stop := make(chan struct{})
	defer close(stop)
	go pumpFromFd(fd, tunDev, stop)
	go pumpToFd(fd, tunDev, stop)
	return runOverNet(ctx, tunnelNet{tnet, local}, req)
}

func pumpFromFd(fd int, dev tun.Device, stop chan struct{}) {
	buf := make([]byte, 65535)
	for {
		select {
		case <-stop:
			return
		default:
		}
		// Poll so the goroutine notices stop without closing the fd under it.
		fds := []unix.PollFd{{Fd: int32(fd), Events: unix.POLLIN}}
		n, err := unix.Poll(fds, 200)
		if err != nil && err != unix.EINTR {
			return
		}
		if n <= 0 {
			continue
		}
		m, err := unix.Read(fd, buf)
		if err != nil || m <= 0 {
			if err == unix.EAGAIN || err == unix.EINTR {
				continue
			}
			return
		}
		pkt := make([]byte, m)
		copy(pkt, buf[:m])
		dev.Write([][]byte{pkt}, 0)
	}
}

func pumpToFd(fd int, dev tun.Device, stop chan struct{}) {
	bufs := [][]byte{make([]byte, 65535)}
	sizes := []int{0}
	for {
		n, err := dev.Read(bufs, sizes, 0)
		if err != nil {
			return
		}
		select {
		case <-stop:
			return
		default:
		}
		for i := 0; i < n; i++ {
			unix.Write(fd, bufs[i][:sizes[i]])
		}
	}
}

func toJSON(v any) string {
	b, _ := json.Marshal(v)
	return string(b)
}

// ProbeJSON is the string-in/string-out form used by the JNI layer.
func ProbeJSON(reqJSON string) string {
	var req ProbeRequest
	if err := json.Unmarshal([]byte(reqJSON), &req); err != nil {
		return toJSON(ProbeResult{Error: "bad request: " + err.Error(), ErrorKind: "config"})
	}
	return toJSON(Probe(req))
}

// ProbeFdJSON is ProbeOverPacketFd for the JNI layer.
func ProbeFdJSON(fd int, reqJSON string) string {
	var req ProbeRequest
	if err := json.Unmarshal([]byte(reqJSON), &req); err != nil {
		unix.Close(fd)
		return toJSON(ProbeResult{Error: "bad request: " + err.Error(), ErrorKind: "config"})
	}
	return toJSON(ProbeOverPacketFd(fd, req))
}

// MeasureJSON measures targets with system sockets ("bypassVpn": outside
// the tunnel).
func MeasureJSON(reqJSON string) string {
	var req struct {
		Targets   []Target       `json:"targets"`
		Options   MeasureOptions `json:"options"`
		BypassVPN bool           `json:"bypassVpn"`
	}
	if err := json.Unmarshal([]byte(reqJSON), &req); err != nil {
		return toJSON(map[string]string{"error": err.Error()})
	}
	return toJSON(struct {
		Targets []TargetResult `json:"targets"`
	}{MeasureSystem(req.Targets, req.Options, req.BypassVPN)})
}
