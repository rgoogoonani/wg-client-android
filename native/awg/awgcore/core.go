// Package awgcore holds the platform independent part of the AmneziaWG
// bridge: tunnel bookkeeping, log capture and the userspace "real delay"
// probe. The cgo/JNI layer in the parent package is a thin wrapper around it,
// which keeps everything here testable with plain `go test`.
package awgcore

import (
	"errors"
	"fmt"
	"math"
	"strings"
	"sync"
	"time"

	"github.com/amnezia-vpn/amneziawg-go/v3/conn"
	"github.com/amnezia-vpn/amneziawg-go/v3/device"
	"github.com/amnezia-vpn/amneziawg-go/v3/tun"
)

// Version of the bridge API. Bump when the exported surface changes.
const BridgeVersion = "1.0.0"

// EngineVersion is the amneziawg-go module version the bridge is built with.
const EngineVersion = "amneziawg-go/v3 v3.1.20261116"

type tunnel struct {
	name   string
	dev    *device.Device
	closed bool
	// attempts are the handshakes that came to nothing. This is the only sign
	// of a dead server: keepalives are never answered, so a tunnel without
	// traffic sends and hears nothing for good reason.
	attempts *attempts
}

var (
	tunnelsMu sync.Mutex
	tunnels   = map[int32]*tunnel{}
)

// ErrNoSuchTunnel is returned for an unknown handle.
var ErrNoSuchTunnel = errors.New("no such tunnel")

// TurnOn creates an AmneziaWG device on top of tunDev, applies the UAPI
// settings and brings it up. It returns a non negative handle.
//
// On failure the TUN device is closed by this function.
func TurnOn(name string, tunDev tun.Device, bind conn.Bind, settings string) (int32, error) {
	logger := NewLogger(name)
	if bind == nil {
		bind = NewBind()
	}
	attempts := countAttempts(logger)
	dev := device.NewDevice(tunDev, bind, logger)
	if err := dev.IpcSet(settings); err != nil {
		dev.Close()
		return -1, fmt.Errorf("invalid configuration: %w", err)
	}
	// Mobile networks change addresses all the time. Keep the configured
	// endpoint instead of roaming to whatever address answered last.
	dev.DisableSomeRoamingForBrokenMobileSemantics()
	if err := dev.Up(); err != nil {
		dev.Close()
		return -1, fmt.Errorf("bringing device up: %w", err)
	}
	greet(dev)

	tunnelsMu.Lock()
	defer tunnelsMu.Unlock()
	var handle int32
	for handle = 0; handle < math.MaxInt32; handle++ {
		if _, used := tunnels[handle]; !used {
			break
		}
	}
	if handle == math.MaxInt32 {
		dev.Close()
		return -1, errors.New("too many tunnels")
	}
	tunnels[handle] = &tunnel{name: name, dev: dev, attempts: attempts}
	logger.Verbosef("Tunnel %q is up (handle %d)", name, handle)
	return handle, nil
}

// attempts counts handshakes since the last one that succeeded.
type attempts struct {
	mu   sync.Mutex
	n    int
	last time.Time
}

func (a *attempts) add(n int) {
	a.mu.Lock()
	defer a.mu.Unlock()
	a.n += n
	a.last = time.Now()
}

func (a *attempts) reset() {
	a.mu.Lock()
	defer a.mu.Unlock()
	a.n = 0
}

// since returns the attempts made after a handshake that succeeded at that time.
func (a *attempts) since(success time.Time) int {
	a.mu.Lock()
	defer a.mu.Unlock()
	if success.After(a.last) {
		a.n = 0
	}
	return a.n
}

// countAttempts follows the engine's own messages, the only place where it
// tells how its handshakes fare.
//
// The server's attempts count as well. When only the way to the server is
// blocked it keeps asking for a handshake and never hears the answer, and as
// long as it asks, this side has no reason to start one.
func countAttempts(l *device.Logger) *attempts {
	a := new(attempts)
	verbose := l.Verbosef
	l.Verbosef = func(format string, args ...any) {
		switch {
		case strings.Contains(format, "Handshake did not complete after %d seconds"),
			strings.Contains(format, "Received handshake initiation"):
			a.add(1)
		case strings.Contains(format, "Handshake did not complete after %d attempts"):
			a.add(100) // it gave up
		case strings.Contains(format, "Received handshake response"):
			a.reset()
		}
		verbose(format, args...)
	}
	return a
}

func get(handle int32) (*tunnel, error) {
	tunnelsMu.Lock()
	defer tunnelsMu.Unlock()
	t, ok := tunnels[handle]
	if !ok {
		return nil, ErrNoSuchTunnel
	}
	return t, nil
}

// TurnOff closes the device of a tunnel. Unknown handles are ignored.
func TurnOff(handle int32) {
	tunnelsMu.Lock()
	t, ok := tunnels[handle]
	delete(tunnels, handle)
	tunnelsMu.Unlock()
	if !ok {
		return
	}
	t.dev.Close()
	logf("I", t.name, "Tunnel closed")
}

// TurnOffAll closes every tunnel. Used when the VPN service is destroyed.
func TurnOffAll() {
	tunnelsMu.Lock()
	all := tunnels
	tunnels = map[int32]*tunnel{}
	tunnelsMu.Unlock()
	for _, t := range all {
		t.dev.Close()
	}
}

// GetConfig returns the UAPI "get" dump of a tunnel. It contains the
// per-peer counters (rx_bytes, tx_bytes, last_handshake_time_sec, ...) and
// one line of our own at the end: unanswered_handshakes.
func GetConfig(handle int32) (string, error) {
	t, err := get(handle)
	if err != nil {
		return "", err
	}
	dump, err := t.dev.IpcGet()
	if err != nil {
		return "", err
	}
	var success time.Time
	for _, p := range ParseStats(dump) {
		if at := time.Unix(p.LastHandshakeSec, p.LastHandshakeNsec); at.After(success) {
			success = at
		}
	}
	return fmt.Sprintf("%sunanswered_handshakes=%d\n", dump, t.attempts.since(success)), nil
}

// SetConfig applies additional UAPI settings on a running tunnel.
func SetConfig(handle int32, settings string) error {
	t, err := get(handle)
	if err != nil {
		return err
	}
	return t.dev.IpcSet(settings)
}

// SocketFds returns the IPv4 and IPv6 UDP sockets used by a tunnel so the
// caller can exclude them from the VPN routing (VpnService.protect). -1 means
// "not available".
func SocketFds(handle int32) (v4, v6 int, err error) {
	t, err := get(handle)
	if err != nil {
		return -1, -1, err
	}
	v4, v6 = -1, -1
	if peek, ok := t.dev.Bind().(conn.PeekLookAtSocketFd); ok {
		v4 = safePeek(peek.PeekLookAtSocketFd4)
		v6 = safePeek(peek.PeekLookAtSocketFd6)
	}
	return v4, v6, nil
}

// safePeek guards against the upstream bind dereferencing a nil socket when
// an address family is unavailable (e.g. no IPv6 on the current network).
func safePeek(f func() (int, error)) (fd int) {
	defer func() {
		if recover() != nil {
			fd = -1
		}
	}()
	fd, err := f()
	if err != nil {
		return -1
	}
	return fd
}

// BindUpdate re-creates the UDP sockets, e.g. after the underlying network
// changed (Wi-Fi <-> mobile data). New socket fds must be protected again.
func BindUpdate(handle int32) error {
	t, err := get(handle)
	if err != nil {
		return err
	}
	if err := t.dev.BindUpdate(); err != nil {
		return err
	}
	t.attempts.reset()
	greet(t.dev)
	return nil
}

// greet sends an empty packet to every peer. WireGuard is silent until there
// is traffic, so without it a config that has no PersistentKeepalive would
// never shake hands on an idle phone, and after a network change the server
// would keep sending to the old address.
func greet(dev *device.Device) {
	dump, err := dev.IpcGet()
	if err != nil {
		return
	}
	for _, p := range ParseStats(dump) {
		var pk device.NoisePublicKey
		if p.Endpoint == "" || pk.FromHex(p.PublicKeyHex) != nil {
			continue
		}
		if peer := dev.LookupPeer(pk); peer != nil {
			peer.SendKeepalive()
		}
	}
}

// PeerStats is a parsed subset of the UAPI dump.
type PeerStats struct {
	PublicKeyHex        string
	Endpoint            string
	RxBytes             uint64
	TxBytes             uint64
	LastHandshakeSec    int64
	LastHandshakeNsec   int64
	PersistentKeepalive string
}

// ParseStats extracts the per-peer counters from a UAPI dump.
func ParseStats(uapi string) []PeerStats {
	var out []PeerStats
	var cur *PeerStats
	for _, line := range strings.Split(uapi, "\n") {
		k, v, ok := strings.Cut(line, "=")
		if !ok {
			continue
		}
		switch k {
		case "public_key":
			out = append(out, PeerStats{PublicKeyHex: v})
			cur = &out[len(out)-1]
		case "endpoint":
			if cur != nil {
				cur.Endpoint = v
			}
		case "rx_bytes":
			if cur != nil {
				fmt.Sscan(v, &cur.RxBytes)
			}
		case "tx_bytes":
			if cur != nil {
				fmt.Sscan(v, &cur.TxBytes)
			}
		case "last_handshake_time_sec":
			if cur != nil {
				fmt.Sscan(v, &cur.LastHandshakeSec)
			}
		case "last_handshake_time_nsec":
			if cur != nil {
				fmt.Sscan(v, &cur.LastHandshakeNsec)
			}
		case "persistent_keepalive_interval":
			if cur != nil {
				cur.PersistentKeepalive = v
			}
		}
	}
	return out
}
