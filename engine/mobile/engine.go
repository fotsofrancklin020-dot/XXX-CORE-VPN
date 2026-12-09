package mobile

import (
	"context"
	"errors"
	"fmt"
	"net"
	"os"
	"syscall"
	"strings"
	"sync"
	"time"

	"github.com/fotsofrancklin020-dot/xxx-core-udp/client"
	"github.com/fotsofrancklin020-dot/xxx-core-udp/transport"
	"github.com/fotsofrancklin020-dot/xxx-core-udp/tun"
)

// SocketProtector is implemented by Android and delegates to VpnService.protect(fd).
type SocketProtector interface {
	Protect(fd int) bool
}

// Engine is the gomobile-facing Android API for the native XXX-CORE UDP engine.
type Engine struct {
	mu          sync.Mutex
	client      *client.Client
	device      *tun.FileDevice
	packetConn  net.PacketConn
	cancel      context.CancelFunc
	startCancel context.CancelFunc
	done        chan struct{}
	starting    bool
	running     bool
	lastError   string
}

func NewEngine() *Engine { return &Engine{} }

// Start takes ownership of tunFD on every path. The UDP socket is created
// natively and protected through the Android callback before its first packet.
func (e *Engine) Start(tunFD, mtu int, host string, port int, serverName, token string, allowInsecure bool, protector SocketProtector) error {
	e.mu.Lock()
	if e.starting || e.running || e.client != nil {
		e.mu.Unlock()
		return errors.New("XXX-CORE UDP engine already started")
	}
	e.starting = true
	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
	e.startCancel = cancel
	e.mu.Unlock()

	committed := false
	defer func() {
		cancel()
		e.mu.Lock()
		e.starting = false
		if !committed {
			e.startCancel = nil
		}
		e.mu.Unlock()
	}()

	if tunFD < 0 || protector == nil {
		closeFD(tunFD, "xxxcore-tun-invalid")
		return errors.New("valid TUN descriptor and Android socket protector required")
	}
	if mtu < 576 || mtu > 65535 {
		closeFD(tunFD, "xxxcore-tun-invalid")
		return errors.New("invalid TUN MTU")
	}
	host, serverName, token = strings.TrimSpace(host), strings.TrimSpace(serverName), strings.TrimSpace(token)
	if host == "" || port < 1 || port > 65535 || token == "" {
		closeFD(tunFD, "xxxcore-tun-invalid")
		return errors.New("server host, valid port and UDP credential are required")
	}
	if serverName == "" {
		serverName = host
	}

	device, err := tun.NewFileDevice(uintptr(tunFD), mtu)
	if err != nil {
		closeFD(tunFD, "xxxcore-tun-invalid")
		return fmt.Errorf("wrap Android TUN: %w", err)
	}
	deviceOwned := true
	defer func() {
		if deviceOwned { _ = device.Close() }
	}()

	// Resolve hostnames through sockets protected by VpnService as well.
	// Otherwise DNS may be routed back into the VPN whose server is unresolved.
	resolver := &net.Resolver{
		PreferGo: true,
		Dial: func(resolveCtx context.Context, network, address string) (net.Conn, error) {
			dialer := &net.Dialer{
				Control: func(network, address string, raw syscall.RawConn) error {
					var protectErr error
					if err := raw.Control(func(fd uintptr) {
						if !protector.Protect(int(fd)) {
							protectErr = errors.New("VpnService.protect(fd) rejected DNS socket")
						}
					}); err != nil { return err }
					return protectErr
				},
			}
			return dialer.DialContext(resolveCtx, network, address)
		},
	}
	var remoteIP net.IP
	if parsed := net.ParseIP(host); parsed != nil {
		remoteIP = parsed
	} else {
		answers, lookupErr := resolver.LookupIPAddr(ctx, host)
		if lookupErr != nil { return fmt.Errorf("resolve UDP server through protected DNS: %w", lookupErr) }
		if len(answers) == 0 { return errors.New("server hostname resolved to no IP addresses") }
		remoteIP = answers[0].IP
	}
	remote := &net.UDPAddr{IP: remoteIP, Port: port}
	tlsConfig, err := transport.ClientTLS(serverName)
	if err != nil { return err }
	tlsConfig.InsecureSkipVerify = allowInsecure // Explicit user opt-in only.

	// Create the UDP socket in Go, then ask Android to protect its descriptor
	// before QUIC sends the first packet. This prevents VPN routing recursion.
	packetConn, err := net.ListenUDP("udp", &net.UDPAddr{IP: net.IPv4zero})
	if err != nil { return fmt.Errorf("create UDP socket: %w", err) }
	packetOwned := true
	defer func() { if packetOwned { _ = packetConn.Close() } }()
	rawConn, err := packetConn.SyscallConn()
	if err != nil { return fmt.Errorf("access UDP socket descriptor: %w", err) }
	var protectErr error
	if err := rawConn.Control(func(fd uintptr) {
		if !protector.Protect(int(fd)) {
			protectErr = errors.New("VpnService.protect(fd) rejected UDP socket")
		}
	}); err != nil {
		return fmt.Errorf("inspect UDP socket: %w", err)
	}
	if protectErr != nil { return protectErr }

	udpClient, err := client.DialWithPacketConn(ctx, packetConn, remote, tlsConfig, transport.DefaultQUICConfig(), token)
	if err != nil {
		return fmt.Errorf("XXX-CORE UDP handshake: %w", err)
	}

	runCtx, runCancel := context.WithCancel(context.Background())
	e.mu.Lock()
	if ctx.Err() != nil || !e.starting {
		e.mu.Unlock()
		runCancel()
		_ = udpClient.Abort()
		return errors.New("XXX-CORE UDP start cancelled")
	}
	e.client, e.device, e.packetConn = udpClient, device, packetConn
	e.cancel, e.done = runCancel, make(chan struct{})
	e.startCancel = nil
	e.running = true
	e.lastError = ""
	committed = true
	deviceOwned, packetOwned = false, false
	done := e.done
	e.mu.Unlock()

	go func() {
		runErr := udpClient.RunTunnel(runCtx, device)
		e.mu.Lock()
		if runErr != nil && !errors.Is(runErr, context.Canceled) {
			e.lastError = runErr.Error()
		}
		e.running = false
		e.mu.Unlock()
		close(done)
	}()
	return nil
}

// Stop cancels either an in-progress handshake or an active tunnel.
func (e *Engine) Stop() error {
	e.mu.Lock()
	startCancel := e.startCancel
	cancel, c, d, pc, done := e.cancel, e.client, e.device, e.packetConn, e.done
	e.startCancel = nil
	e.client, e.device, e.packetConn, e.cancel, e.done = nil, nil, nil, nil, nil
	e.running = false
	e.mu.Unlock()

	if startCancel != nil { startCancel() }
	if cancel != nil { cancel() }
	if c != nil { _ = c.Abort() }
	if d != nil { _ = d.Close() }
	if pc != nil { _ = pc.Close() }
	if done != nil { <-done }
	return nil
}

func (e *Engine) IsRunning() bool {
	e.mu.Lock()
	defer e.mu.Unlock()
	return e.running
}

func (e *Engine) UploadBytes() int64 {
	e.mu.Lock()
	c := e.client
	e.mu.Unlock()
	if c == nil { return 0 }
	return int64(c.Stats().UploadBytes)
}

func (e *Engine) DownloadBytes() int64 {
	e.mu.Lock()
	c := e.client
	e.mu.Unlock()
	if c == nil { return 0 }
	return int64(c.Stats().DownloadBytes)
}

func (e *Engine) LastError() string {
	e.mu.Lock()
	defer e.mu.Unlock()
	return e.lastError
}

func closeFD(fd int, name string) {
	if fd >= 0 {
		if f := os.NewFile(uintptr(fd), name); f != nil { _ = f.Close() }
	}
}
