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
	"sync"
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
	// ScoreMs is the number used for ranking; -1 when unreachable.
	ScoreMs float64 `json:"scoreMs"`
	Method  string  `json:"method,omitempty"` // icmp | tcp
	Error   string  `json:"error,omitempty"`
}

// MeasureOptions controls how many samples are taken.
type MeasureOptions struct {
	ICMPCount int `json:"icmpCount"`
	TCPCount  int `json:"tcpCount"`
	TimeoutMs int `json:"timeoutMs"` // per sample
}

func (o *MeasureOptions) defaults() {
	if o.ICMPCount <= 0 {
		o.ICMPCount = 5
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

func (t tunnelNet) ping(ctx context.Context, addr netip.Addr, seq int, timeout time.Duration) (time.Duration, error) {
	// gVisor needs the concrete interface address of the same family as
	// the source; an unspecified source never receives the reply.
	var local netip.Addr
	for _, a := range t.local {
		if a.Is4() == addr.Is4() {
			local = a
			break
		}
	}
	if !local.IsValid() {
		return 0, errors.New("no local address for this address family")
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
	case *icmpPacketConn:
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
	addr := addrs[0]
	for _, a := range addrs {
		if a.Is4() {
			addr = a
			break
		}
	}
	res.Address = addr.String()
	timeout := time.Duration(o.TimeoutMs) * time.Millisecond

	var wg sync.WaitGroup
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
			var best *Stats
			bestPort := 0
			for _, port := range t.TCPPorts {
				var samples []time.Duration
				for i := 0; i < o.TCPCount && ctx.Err() == nil; i++ {
					cctx, cancel := context.WithTimeout(ctx, timeout)
					start := time.Now()
					c, err := nw.dialTCP(cctx, netip.AddrPortFrom(addr, uint16(port)))
					cancel()
					if err == nil {
						samples = append(samples, time.Since(start))
						c.Close()
					}
				}
				st := summarize(samples, o.TCPCount)
				if best == nil || (st.Received > 0 && (best.Received == 0 || st.MedianMs < best.MedianMs)) {
					best, bestPort = st, port
				}
				if st.Received == o.TCPCount {
					break // first fully working port is enough
				}
			}
			res.TCP, res.TCPPort = best, bestPort
		}()
	}
	wg.Wait()

	switch {
	case res.ICMP != nil && res.ICMP.Received*5 >= res.ICMP.Sent*3:
		res.ScoreMs, res.Method = res.ICMP.MedianMs, "icmp"
	case res.TCP != nil && res.TCP.Received > 0:
		res.ScoreMs, res.Method = res.TCP.MedianMs, "tcp"
	case res.ICMP != nil && res.ICMP.Received > 0:
		res.ScoreMs, res.Method = res.ICMP.MedianMs, "icmp"
	default:
		res.Error = "unreachable"
	}
	return res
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
func MeasureSystem(targets []Target, o MeasureOptions) []TargetResult {
	o.defaults()
	ctx, cancel := context.WithTimeout(context.Background(), time.Duration(o.TimeoutMs*(o.ICMPCount+o.TCPCount*2)+5000)*time.Millisecond)
	defer cancel()
	return measureAll(ctx, systemNet{}, targets, o)
}

// String helps debugging.
func (r TargetResult) String() string {
	return fmt.Sprintf("%s(%s) score=%.1f via %s err=%s", r.Host, r.Address, r.ScoreMs, r.Method, r.Error)
}
