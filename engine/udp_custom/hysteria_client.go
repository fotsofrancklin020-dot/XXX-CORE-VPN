package udpcustom

import (
	"context"
	"fmt"
	"net"
	"strconv"
	"syscall"

	"github.com/apernet/hysteria/core/v2/client"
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

// NewHysteriaClient creates a Hysteria v2 transport client on one UDP port.
// auth must be a server-compatible Hysteria auth string produced by a verified
// profile decoder. This function deliberately does not guess how HTTP Custom
// username/password fields are serialized into that string.
//
// Port ranges are parsed but port hopping is not silently emulated here;
// callers must use the dedicated Hysteria port-hopping PacketConn adapter.
func NewHysteriaClient(cfg Config, auth string, protector SocketProtector) (client.Client, *client.HandshakeInfo, error) {
	if err := cfg.Validate(); err != nil {
		return nil, nil, fmt.Errorf("invalid UDP Custom profile: %w", err)
	}
	if auth == "" {
		return nil, nil, fmt.Errorf("verified Hysteria authentication value is required")
	}

	ranges, err := ParsePortRanges(cfg.Ports)
	if err != nil {
		return nil, nil, err
	}
	if len(ranges) != 1 || ranges[0].First != ranges[0].Last {
		return nil, nil, fmt.Errorf("UDP Custom port hopping is not enabled in this transport adapter")
	}

	host := cfg.Server
	if len(host) > 1 && host[0] == '[' && host[len(host)-1] == ']' {
		host = host[1 : len(host)-1]
	}
	port := strconv.Itoa(int(ranges[0].First))
	serverAddr, err := net.ResolveUDPAddr("udp", net.JoinHostPort(host, port))
	if err != nil {
		return nil, nil, fmt.Errorf("resolve UDP Custom server: %w", err)
	}

	return client.NewClient(&client.Config{
		ConnFactory: ProtectedPacketConnFactory{Protector: protector},
		ServerAddr:  serverAddr,
		Auth:        auth,
		TLSConfig: client.TLSConfig{
			ServerName:         cfg.EffectiveSNI(),
			InsecureSkipVerify: cfg.AllowInsecure,
		},
	})
}
