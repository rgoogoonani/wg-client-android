package awgcore

import (
	"github.com/amnezia-vpn/amneziawg-go/v3/conn"
)

// Protect, when set, excludes a socket from the VPN routing (Android
// VpnService.protect). It is called for every UDP socket the engine opens,
// before the socket is used, so no handshake can ever loop into the tunnel.
var Protect func(fd int) bool

// protectingBind wraps the standard bind and protects its sockets as soon as
// they are opened (initial start and every rebind after a network change).
type protectingBind struct {
	conn.Bind
}

// NewBind returns the bind used for tunnels and probes.
func NewBind() conn.Bind {
	return &protectingBind{Bind: conn.NewDefaultBind()}
}

func (b *protectingBind) Open(port uint16) ([]conn.ReceiveFunc, uint16, error) {
	fns, actual, err := b.Bind.Open(port)
	if err != nil {
		return fns, actual, err
	}
	if p := Protect; p != nil {
		if peek, ok := b.Bind.(conn.PeekLookAtSocketFd); ok {
			for _, f := range []func() (int, error){peek.PeekLookAtSocketFd4, peek.PeekLookAtSocketFd6} {
				if fd := safePeek(f); fd >= 0 && !p(fd) {
					Logf("E", "bind", "failed to protect socket %d", fd)
				}
			}
		}
	}
	return fns, actual, nil
}

func (b *protectingBind) PeekLookAtSocketFd4() (int, error) {
	if peek, ok := b.Bind.(conn.PeekLookAtSocketFd); ok {
		return safePeek(peek.PeekLookAtSocketFd4), nil
	}
	return -1, nil
}

func (b *protectingBind) PeekLookAtSocketFd6() (int, error) {
	if peek, ok := b.Bind.(conn.PeekLookAtSocketFd); ok {
		return safePeek(peek.PeekLookAtSocketFd6), nil
	}
	return -1, nil
}
