package awgcore

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"math/rand/v2"
	"net"
	"net/netip"
	"sort"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"time"

	"golang.org/x/net/icmp"
	"golang.org/x/net/ipv4"
	"golang.org/x/net/ipv6"

	"github.com/amnezia-vpn/amneziawg-go/v3/tun/netstack"
)

// Target is one host to measure (e.g. a game server).
type Target struct {
	Host     string `json:"host"`
	TCPPorts []int  `json:"tcpPorts,omitempty"`
	ICMP     bool   `json:"icmp"`
	// UDPEcho is the port of a UDP beacon that answers any datagram
	// (e.g. Amazon GameLift ping beacons on 7770). 0 = none.
	UDPEcho int `json:"udpEcho,omitempty"`
}

// Stats summarises round-trip times in milliseconds.
type Stats struct {
	Sent     int     `json:"sent"`
	Received int     `json:"received"`
	MinMs    float64 `json:"minMs"`
	MedianMs float64 `json:"medianMs"`
	AvgMs    float64 `json:"avgMs"`
	MaxMs    float64 `json:"maxMs"`
	JitterMs float64 `json:"jitterMs"`
	LossPct  float64 `json:"lossPct"`
}

// TargetResult is the outcome for one target.
type TargetResult struct {
	Host    string `json:"host"`
	Address string `json:"address,omitempty"`
	ICMP    *Stats `json:"icmp,omitempty"`
	TCP     *Stats `json:"tcp,omitempty"`
	TCPPort int    `json:"tcpPort,omitempty"`
	// TCPRefused is set when the TCP numbers come from RST replies
	// (closed port): still one network round trip, but less telling.
	TCPRefused bool   `json:"tcpRefused,omitempty"`
	UDP        *Stats `json:"udp,omitempty"`
	// ScoreMs is the number used for ranking; -1 when unreachable.
	ScoreMs float64 `json:"scoreMs"`
	Method  string  `json:"method,omitempty"` // udp | icmp | tcp
	Error   string  `json:"error,omitempty"`
}

// MeasureOptions controls how many samples are taken.
type MeasureOptions struct {
	ICMPCount int `json:"icmpCount"`
	UDPCount  int `json:"udpCount"`
	TCPCount  int `json:"tcpCount"`
	TimeoutMs int `json:"timeoutMs"` // per sample
}

func (o *MeasureOptions) defaults() {
	if o.ICMPCount <= 0 {
		o.ICMPCount = 5
	}
	if o.UDPCount <= 0 {
		o.UDPCount = 5
	}
	if o.TCPCount <= 0 {
		o.TCPCount = 3
	}
	if o.TimeoutMs <= 0 {
		o.TimeoutMs = 2000
	}
}

// network abstracts "through a userspace tunnel" vs "system sockets".
type network interface {
	lookup(ctx context.Context, host string) ([]netip.Addr, error)
	dialTCP(ctx context.Context, addr netip.AddrPort) (net.Conn, error)
	dialUDP(addr netip.AddrPort) (net.Conn, error)
	ping(ctx context.Context, addr netip.Addr, seq int, timeout time.Duration) (time.Duration, error)
}

// ---- tunnel (gVisor netstack) network

type tunnelNet struct {
	tnet  *netstack.Net
	local []netip.Addr
}

func (t tunnelNet) lookup(ctx context.Context, host string) ([]netip.Addr, error) {
	if ip, err := netip.ParseAddr(host); err == nil {
		return []netip.Addr{ip}, nil
	}
	names, err := t.tnet.LookupContextHost(ctx, host)
	if err != nil {
		return nil, err
	}
	var out []netip.Addr
	for _, n := range names {
		if ip, err := netip.ParseAddr(n); err == nil {
			out = append(out, ip)
		}
	}
	return out, nil
}

func (t tunnelNet) dialTCP(ctx context.Context, addr netip.AddrPort) (net.Conn, error) {
	return t.tnet.DialContextTCPAddrPort(ctx, addr)
}

// localFor returns the tunnel address of the same family as addr. gVisor
// needs a concrete source; an unspecified one never receives the reply.
func (t tunnelNet) localFor(addr netip.Addr) (netip.Addr, error) {
	for _, a := range t.local {
		if a.Is4() == addr.Is4() {
			return a, nil
		}
	}
	return netip.Addr{}, errors.New("no local address for this address family")
}

func (t tunnelNet) dialUDP(addr netip.AddrPort) (net.Conn, error) {
	local, err := t.localFor(addr.Addr())
	if err != nil {
		return nil, err
	}
	return t.tnet.DialUDPAddrPort(netip.AddrPortFrom(local, 0), addr)
}

func (t tunnelNet) ping(ctx context.Context, addr netip.Addr, seq int, timeout time.Duration) (time.Duration, error) {
	local, err := t.localFor(addr)
	if err != nil {
		return 0, err
	}
	pc, err := t.tnet.DialPingAddr(local, addr)
	if err != nil {
		return 0, err
	}
	defer pc.Close()
	return echo(pc, addr, seq, timeout)
}

// ---- system network (active VPN or direct)

type systemNet struct{}

func (systemNet) lookup(ctx context.Context, host string) ([]netip.Addr, error) {
	if ip, err := netip.ParseAddr(host); err == nil {
		return []netip.Addr{ip}, nil
	}
	return net.DefaultResolver.LookupNetIP(ctx, "ip", host)
}

func (systemNet) dialTCP(ctx context.Context, addr netip.AddrPort) (net.Conn, error) {
	var d net.Dialer
	return d.DialContext(ctx, "tcp", addr.String())
}

func (systemNet) dialUDP(addr netip.AddrPort) (net.Conn, error) {
	return net.DialUDP("udp", nil, net.UDPAddrFromAddrPort(addr))
}

func (systemNet) ping(ctx context.Context, addr netip.Addr, seq int, timeout time.Duration) (time.Duration, error) {
	// Unprivileged ICMP ("ping") sockets, allowed for apps on Android.
	nw, laddr := "udp4", "0.0.0.0"
	if addr.Is6() {
		nw, laddr = "udp6", "::"
	}
	c, err := icmp.ListenPacket(nw, laddr)
	if err != nil {
		return 0, err
	}
	defer c.Close()
	return echo(&icmpPacketConn{c}, addr, seq, timeout)
}

type icmpPacketConn struct{ c *icmp.PacketConn }

func (p *icmpPacketConn) WriteTo(b []byte, a net.Addr) (int, error) { return p.c.WriteTo(b, a) }
func (p *icmpPacketConn) ReadFrom(b []byte) (int, net.Addr, error)  { return p.c.ReadFrom(b) }
func (p *icmpPacketConn) SetReadDeadline(t time.Time) error         { return p.c.SetReadDeadline(t) }

type pingConn interface {
	WriteTo([]byte, net.Addr) (int, error)
	ReadFrom([]byte) (int, net.Addr, error)
	SetReadDeadline(time.Time) error
}

func echo(pc pingConn, addr netip.Addr, seq int, timeout time.Duration) (time.Duration, error) {
	payload := []byte("wgclient-ping-" + strconv.Itoa(seq))
	id := rand.IntN(1 << 16)
	var typ icmp.Type = ipv4.ICMPTypeEcho
	proto := 1
	if addr.Is6() {
		typ = ipv6.ICMPTypeEchoRequest
		proto = 58
	}
	msg := icmp.Message{Type: typ, Body: &icmp.Echo{ID: id, Seq: seq, Data: payload}}
	b, err := msg.Marshal(nil)
	if err != nil {
		return 0, err
	}
	var dst net.Addr
	switch pc.(type) {
	case *icmpPacketConn, *udpPingConn:
		dst = &net.UDPAddr{IP: addr.AsSlice()}
	default:
		dst = pingAddr(addr)
	}
	deadline := time.Now().Add(timeout)
	pc.SetReadDeadline(deadline)
	start := time.Now()
	if _, err := pc.WriteTo(b, dst); err != nil {
		return 0, err
	}
	buf := make([]byte, 1500)
	for {
		n, _, err := pc.ReadFrom(buf)
		if err != nil {
			return 0, err
		}
		m, err := icmp.ParseMessage(proto, buf[:n])
		if err != nil {
			continue
		}
		if e, ok := m.Body.(*icmp.Echo); ok && e.Seq == seq && bytes.Equal(e.Data, payload) {
			return time.Since(start), nil
		}
		if time.Now().After(deadline) {
			return 0, errors.New("timeout")
		}
	}
}

func pingAddr(a netip.Addr) net.Addr { return &net.IPAddr{IP: a.AsSlice()} }

// udpEcho sends one datagram on c and waits for any reply carrying the same
// nonce, or (for beacons that answer with their own payload) any reply.
func udpEcho(c net.Conn, seq int, timeout time.Duration) (time.Duration, error) {
	payload := []byte(fmt.Sprintf("wgclient-ping-%d-%d", seq, rand.Uint32()))
	deadline := time.Now().Add(timeout)
	c.SetReadDeadline(deadline)
	start := time.Now()
	if _, err := c.Write(payload); err != nil {
		return 0, err
	}
	buf := make([]byte, 1500)
	for {
		n, err := c.Read(buf)
		if err != nil {
			return 0, err
		}
		// A reflected nonce from an older sample is stale: keep reading.
		if n > 0 && (bytes.Equal(buf[:n], payload) || !bytes.HasPrefix(buf[:n], []byte("wgclient-ping-"))) {
			return time.Since(start), nil
		}
	}
}

// isRefused reports a TCP RST answer (closed port), on system sockets and
// on gVisor alike.
func isRefused(err error) bool {
	return errors.Is(err, syscall.ECONNREFUSED) || strings.Contains(strings.ToLower(err.Error()), "refused")
}

// ---- measurement

func summarize(samples []time.Duration, sent int) *Stats {
	s := &Stats{Sent: sent, Received: len(samples)}
	if sent > 0 {
		s.LossPct = 100 * float64(sent-len(samples)) / float64(sent)
	}
	if len(samples) == 0 {
		return s
	}
	ms := make([]float64, len(samples))
	var sum float64
	for i, d := range samples {
		ms[i] = float64(d.Microseconds()) / 1000
		sum += ms[i]
	}
	// Jitter: mean absolute difference of consecutive samples (RFC 3550 style).
	var jit float64
	for i := 1; i < len(ms); i++ {
		d := ms[i] - ms[i-1]
		if d < 0 {
			d = -d
		}
		jit += d
	}
	if len(ms) > 1 {
		jit /= float64(len(ms) - 1)
	}
	sorted := append([]float64(nil), ms...)
	sort.Float64s(sorted)
	med := sorted[len(sorted)/2]
	if len(sorted)%2 == 0 {
		med = (sorted[len(sorted)/2-1] + sorted[len(sorted)/2]) / 2
	}
	s.MinMs, s.MaxMs, s.MedianMs, s.AvgMs, s.JitterMs = round(sorted[0]), round(sorted[len(sorted)-1]), round(med), round(sum/float64(len(ms))), round(jit)
	return s
}

func round(f float64) float64 { return float64(int64(f*10+0.5)) / 10 }

func measureTarget(ctx context.Context, nw network, t Target, o MeasureOptions) TargetResult {
	o.defaults()
	res := TargetResult{Host: t.Host, ScoreMs: -1}
	addrs, err := nw.lookup(ctx, t.Host)
	if err != nil || len(addrs) == 0 {
		if err == nil {
			err = errors.New("no address")
		}
		res.Error = "dns: " + err.Error()
		return res
	}
	// Prefer IPv4: most game servers and mobile networks are v4.
	addr := preferV4(addrs)
	res.Address = addr.String()
	timeout := time.Duration(o.TimeoutMs) * time.Millisecond

	var wg sync.WaitGroup
	if t.UDPEcho > 0 && t.UDPEcho < 65536 {
		wg.Add(1)
		go func() {
			defer wg.Done()
			res.UDP = measureUDP(ctx, nw, netip.AddrPortFrom(addr, uint16(t.UDPEcho)), o.UDPCount, timeout)
		}()
	}
	if t.ICMP {
		wg.Add(1)
		go func() {
			defer wg.Done()
			var samples []time.Duration
			for i := 0; i < o.ICMPCount && ctx.Err() == nil; i++ {
				if rtt, err := nw.ping(ctx, addr, i+1, timeout); err == nil {
					samples = append(samples, rtt)
				}
				if i < o.ICMPCount-1 {
					sleepCtx(ctx, 150*time.Millisecond)
				}
			}
			res.ICMP = summarize(samples, o.ICMPCount)
		}()
	}
	if len(t.TCPPorts) > 0 {
		wg.Add(1)
		go func() {
			defer wg.Done()
			res.TCP, res.TCPPort, res.TCPRefused = measureTCP(ctx, nw, addr, t.TCPPorts, o.TCPCount, timeout)
		}()
	}
	wg.Wait()
	res.ScoreMs, res.Method = pickScore(res)
	if res.Method == "" {
		res.Error = "unreachable"
	}
	return res
}

// mostly reports whether at least 3 of 5 samples came back.
func mostly(s *Stats) bool { return s != nil && s.Received > 0 && s.Received*5 >= s.Sent*3 }

// pickScore applies the ranking rule shared with the Windows client:
// UDP beacon, then ICMP (each when >= 60% of samples returned), then TCP,
// then whatever partial UDP/ICMP answers exist.
func pickScore(r TargetResult) (float64, string) {
	switch {
	case mostly(r.UDP):
		return r.UDP.MedianMs, "udp"
	case mostly(r.ICMP):
		return r.ICMP.MedianMs, "icmp"
	case r.TCP != nil && r.TCP.Received > 0:
		return r.TCP.MedianMs, "tcp"
	case r.UDP != nil && r.UDP.Received > 0:
		return r.UDP.MedianMs, "udp"
	case r.ICMP != nil && r.ICMP.Received > 0:
		return r.ICMP.MedianMs, "icmp"
	}
	return -1, ""
}

func measureUDP(ctx context.Context, nw network, ap netip.AddrPort, count int, timeout time.Duration) *Stats {
	c, err := nw.dialUDP(ap)
	if err != nil {
		return summarize(nil, count)
	}
	defer c.Close()
	var samples []time.Duration
	for i := 0; i < count && ctx.Err() == nil; i++ {
		if rtt, err := udpEcho(c, i+1, timeout); err == nil {
			samples = append(samples, rtt)
		}
		if i < count-1 {
			// GameLift beacons allow 3 requests/s per source port.
			sleepCtx(ctx, 350*time.Millisecond)
		}
	}
	return summarize(samples, count)
}

// measureTCP times TCP handshakes on each port in turn. A port that accepts
// connections beats one that only answers with RST; the first port that
// accepts every attempt ends the search.
func measureTCP(ctx context.Context, nw network, addr netip.Addr, ports []int, count int, timeout time.Duration) (*Stats, int, bool) {
	var best *Stats
	bestPort, bestRefused := 0, false
	better := func(st *Stats, refused bool) bool {
		switch {
		case best == nil:
			return true
		case st.Received == 0:
			return false
		case best.Received == 0:
			return true
		case refused != bestRefused:
			return !refused
		}
		return st.MedianMs < best.MedianMs
	}
	for _, port := range ports {
		if port <= 0 || port > 65535 {
			continue
		}
		var samples []time.Duration
		accepted := 0
		for i := 0; i < count && ctx.Err() == nil; i++ {
			cctx, cancel := context.WithTimeout(ctx, timeout)
			start := time.Now()
			c, err := nw.dialTCP(cctx, netip.AddrPortFrom(addr, uint16(port)))
			rtt := time.Since(start)
			cancel()
			switch {
			case err == nil:
				samples = append(samples, rtt)
				accepted++
				c.Close()
			case isRefused(err):
				samples = append(samples, rtt)
			}
		}
		st := summarize(samples, count)
		refused := len(samples) > 0 && accepted == 0
		if better(st, refused) {
			best, bestPort, bestRefused = st, port, refused
		}
		if accepted == count {
			break
		}
	}
	return best, bestPort, bestRefused
}

func sleepCtx(ctx context.Context, d time.Duration) {
	select {
	case <-ctx.Done():
	case <-time.After(d):
	}
}

func measureAll(ctx context.Context, nw network, targets []Target, o MeasureOptions) []TargetResult {
	out := make([]TargetResult, len(targets))
	var wg sync.WaitGroup
	sem := make(chan struct{}, 4)
	for i, t := range targets {
		wg.Add(1)
		go func() {
			defer wg.Done()
			sem <- struct{}{}
			defer func() { <-sem }()
			out[i] = measureTarget(ctx, nw, t, o)
		}()
	}
	wg.Wait()
	return out
}

// MeasureSystem measures targets with normal sockets: through the active
// VPN when one is up (the app itself is routed through it), else directly.
// With bypassVPN every socket is protected, measuring the user's own line.
func MeasureSystem(targets []Target, o MeasureOptions, bypassVPN ...bool) []TargetResult {
	o.defaults()
	ctx, cancel := context.WithTimeout(context.Background(), measureBudget(o))
	defer cancel()
	return measureAll(ctx, netFor(len(bypassVPN) > 0 && bypassVPN[0]), targets, o)
}

// measureBudget is the upper bound for one measurement round of all targets.
func measureBudget(o MeasureOptions) time.Duration {
	return time.Duration(o.TimeoutMs*(o.ICMPCount+o.UDPCount+o.TCPCount*2)+5000) * time.Millisecond
}

// String helps debugging.
func (r TargetResult) String() string {
	return fmt.Sprintf("%s(%s) score=%.1f via %s err=%s", r.Host, r.Address, r.ScoreMs, r.Method, r.Error)
}
