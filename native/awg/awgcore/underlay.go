package awgcore

import (
	"context"
	"encoding/json"
	"errors"
	"net"
	"net/netip"
	"os"
	"syscall"
	"time"

	"golang.org/x/sys/unix"
)

// bypassNet measures outside the VPN: every socket is protected before it
// sends anything, so samples describe the user's own line to a host (the
// "underlay": phone -> router -> ISP -> VPN server).
type bypassNet struct{ systemNet }

var errNotProtected = errors.New("could not exclude socket from the VPN")

func protectFd(fd int) error {
	if p := Protect; p != nil && !p(fd) {
		return errNotProtected
	}
	return nil
}

func protectControl(_, _ string, c syscall.RawConn) error {
	var perr error
	if err := c.Control(func(fd uintptr) { perr = protectFd(int(fd)) }); err != nil {
		return err
	}
	return perr
}

func (bypassNet) dialTCP(ctx context.Context, addr netip.AddrPort) (net.Conn, error) {
	d := net.Dialer{Control: protectControl}
	return d.DialContext(ctx, "tcp", addr.String())
}

func (bypassNet) dialUDP(addr netip.AddrPort) (net.Conn, error) {
	d := net.Dialer{Control: protectControl}
	return d.Dial("udp", addr.String())
}

func (bypassNet) ping(ctx context.Context, addr netip.Addr, seq int, timeout time.Duration) (time.Duration, error) {
	pc, err := listenPing(addr.Is6())
	if err != nil {
		return 0, err
	}
	defer pc.Close()
	return echo(&udpPingConn{pc}, addr, seq, timeout)
}

// listenPing opens an unprivileged ICMP ("ping") socket and protects it
// before use; x/net/icmp gives no hook between socket() and first send.
func listenPing(v6 bool) (net.PacketConn, error) {
	family, proto := unix.AF_INET, unix.IPPROTO_ICMP
	var sa unix.Sockaddr = &unix.SockaddrInet4{}
	if v6 {
		family, proto, sa = unix.AF_INET6, unix.IPPROTO_ICMPV6, &unix.SockaddrInet6{}
	}
	fd, err := unix.Socket(family, unix.SOCK_DGRAM|unix.SOCK_CLOEXEC, proto)
	if err != nil {
		return nil, err
	}
	if err := protectFd(fd); err != nil {
		unix.Close(fd)
		return nil, err
	}
	if err := unix.Bind(fd, sa); err != nil {
		unix.Close(fd)
		return nil, err
	}
	f := os.NewFile(uintptr(fd), "ping")
	defer f.Close() // FilePacketConn dups the descriptor
	return net.FilePacketConn(f)
}

// udpPingConn adapts a ping socket (seen by Go as a UDP socket) to pingConn.
type udpPingConn struct{ net.PacketConn }

func (u *udpPingConn) WriteTo(b []byte, a net.Addr) (int, error) {
	if ip, ok := a.(*net.IPAddr); ok {
		a = &net.UDPAddr{IP: ip.IP}
	}
	return u.PacketConn.WriteTo(b, a)
}

// SampleRequest asks for one round-trip sample, used for live (1 s) line
// monitoring where the caller keeps the rolling window.
type SampleRequest struct {
	Host      string `json:"host"`
	Method    string `json:"method"` // icmp | tcp | udp
	Port      int    `json:"port,omitempty"`
	BypassVPN bool   `json:"bypassVpn"`
	TimeoutMs int    `json:"timeoutMs"`
	Seq       int    `json:"seq"`
}

// SampleResult is one sample; RttMs is -1 on timeout or error.
type SampleResult struct {
	RttMs   float64 `json:"rttMs"`
	Refused bool    `json:"refused,omitempty"`
	Error   string  `json:"error,omitempty"`
}

func netFor(bypass bool) network {
	if bypass {
		return bypassNet{}
	}
	return systemNet{}
}

// Sample takes one sample with the given method.
func Sample(req SampleRequest) SampleResult {
	if req.TimeoutMs <= 0 {
		req.TimeoutMs = 1000
	}
	timeout := time.Duration(req.TimeoutMs) * time.Millisecond
	ctx, cancel := context.WithTimeout(context.Background(), timeout+time.Second)
	defer cancel()
	nw := netFor(req.BypassVPN)
	addrs, err := nw.lookup(ctx, req.Host)
	if err != nil || len(addrs) == 0 {
		return SampleResult{RttMs: -1, Error: "dns"}
	}
	addr := preferV4(addrs)
	fail := func(err error) SampleResult { return SampleResult{RttMs: -1, Error: err.Error()} }
	ms := func(d time.Duration) float64 { return round(float64(d.Microseconds()) / 1000) }
	switch req.Method {
	case "icmp":
		rtt, err := nw.ping(ctx, addr, req.Seq&0xffff, timeout)
		if err != nil {
			return fail(err)
		}
		return SampleResult{RttMs: ms(rtt)}
	case "tcp":
		cctx, ccancel := context.WithTimeout(ctx, timeout)
		defer ccancel()
		start := time.Now()
		c, err := nw.dialTCP(cctx, netip.AddrPortFrom(addr, uint16(req.Port)))
		rtt := time.Since(start)
		switch {
		case err == nil:
			c.Close()
			return SampleResult{RttMs: ms(rtt)}
		case isRefused(err):
			return SampleResult{RttMs: ms(rtt), Refused: true}
		}
		return fail(err)
	case "udp":
		c, err := nw.dialUDP(netip.AddrPortFrom(addr, uint16(req.Port)))
		if err != nil {
			return fail(err)
		}
		defer c.Close()
		rtt, err := udpEcho(c, req.Seq, timeout)
		if err != nil {
			return fail(err)
		}
		return SampleResult{RttMs: ms(rtt)}
	}
	return SampleResult{RttMs: -1, Error: "unknown method"}
}

func preferV4(addrs []netip.Addr) netip.Addr {
	for _, a := range addrs {
		if a.Is4() {
			return a
		}
	}
	return addrs[0]
}

// SampleJSON is Sample for the JNI layer.
func SampleJSON(reqJSON string) string {
	var req SampleRequest
	if err := json.Unmarshal([]byte(reqJSON), &req); err != nil {
		return toJSON(SampleResult{RttMs: -1, Error: "bad request: " + err.Error()})
	}
	return toJSON(Sample(req))
}
