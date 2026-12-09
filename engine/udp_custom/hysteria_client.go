package udpcustom

import (
	"context"
	"fmt"
	"net"
	"strconv"
	"syscall"
	"time"

	"github.com/apernet/hysteria/core/v2/client"
	"github.com/apernet/hysteria/extras/v2/transport/udphop"
)

// SocketProtector is implemented by the Android VpnService bridge. The UDP
// socket must be protected before it is used, or it may be captured by TUN.
type SocketProtector interface {
	Protect(fd int) bool
}

// ProtectedPacketConnFactory creates the UDP socket used by Hysteria and
// applies Android VpnService.protect(fd) before returning it.
type ProtectedPacketConnFactory struct {
	Protector SocketProtector
}

func (f ProtectedPacketConnFactory) New(_ net.Addr) (net.PacketConn, error) {
	return f.listenProtectedUDP()
}

func (f ProtectedPacketConnFactory) listenProtectedUDP() (net.PacketConn, error) {
	if f.Protector == nil {
		return nil, fmt.Errorf("UDP Custom socket protector is required")
	}

	lc := net.ListenConfig{
		Control: func(_, _ string, raw syscall.RawConn) error {
			var protectErr error
			if err := raw.Control(func(fd uintptr) {
				if !f.Protector.Protect(int(fd)) {
					protectErr = fmt.Errorf("Android rejected UDP socket protection")
				}
			}); err != nil {
				return err
			}
			return protectErr
		},
	}
	conn, err := lc.ListenPacket(context.Background(), "udp", ":0")
	if err != nil {
		return nil, fmt.Errorf("create protected UDP Custom socket: %w", err)
	}
	return conn, nil
}

// PortHoppingPacketConnFactory creates protected UDP sockets and delegates
// destination-port rotation to Hysteria's maintained UDP-hop PacketConn.
type PortHoppingPacketConnFactory struct {
	Protector   SocketProtector
	HopInterval time.Duration
}

func (f PortHoppingPacketConnFactory) New(addr net.Addr) (net.PacketConn, error) {
	if addr == nil {
		return nil, fmt.Errorf("UDP Custom hopping server address is required")
	}
	hopAddr, ok := addr.(*udphop.UDPHopAddr)
	if !ok {
		return nil, fmt.Errorf("UDP Custom hopping requires a Hysteria UDP-hop address")
	}
	interval := f.HopInterval
	if interval == 0 {
		interval = 30 * time.Second
	}
	if interval < 5*time.Second {
		return nil, fmt.Errorf("UDP Custom hop interval must be at least 5 seconds")
	}
	protected := ProtectedPacketConnFactory{Protector: f.Protector}
	return udphop.NewUDPHopPacketConn(
		hopAddr,
		udphop.HopIntervalConfig{Min: interval, Max: interval},
		protected.listenProtectedUDP,
	)
}

// NewHysteriaClient creates a Hysteria v2 client using Hysteria's UDP-hop
// PacketConn for a single port, a list, or an inclusive port range. auth must
// be a server-compatible value produced by a verified profile decoder; this
// function does not guess HTTP Custom credential serialization.
func NewHysteriaClient(cfg Config, auth string, protector SocketProtector) (client.Client, *client.HandshakeInfo, error) {
	if err := cfg.Validate(); err != nil {
		return nil, nil, fmt.Errorf("invalid UDP Custom profile: %w", err)
	}
	if auth == "" {
		return nil, nil, fmt.Errorf("verified Hysteria authentication value is required")
	}

	serverAddrText, err := cfg.ServerAddress()
	if err != nil {
		return nil, nil, err
	}
	serverAddr, err := udphop.ResolveUDPHopAddr(serverAddrText)
	if err != nil {
		return nil, nil, fmt.Errorf("resolve UDP Custom hopping server: %w", err)
	}

	return client.NewClient(&client.Config{
		ConnFactory: PortHoppingPacketConnFactory{Protector: protector},
		ServerAddr:  serverAddr,
		Auth:        auth,
		TLSConfig: client.TLSConfig{
			ServerName:         cfg.EffectiveSNI(),
			InsecureSkipVerify: cfg.AllowInsecure,
		},
	})
}
