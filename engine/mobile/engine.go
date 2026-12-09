package mobile

import (
	"context"
	"errors"
	"fmt"
	"net"
	"os"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/fotsofrancklin020-dot/xxx-core-udp/client"
	"github.com/fotsofrancklin020-dot/xxx-core-udp/transport"
	"github.com/fotsofrancklin020-dot/xxx-core-udp/tun"
)

// Engine is the gomobile-facing Android API for the native XXX-CORE UDP engine.
// Start takes ownership of both file descriptors, including on failure.
type Engine struct {
	mu         sync.Mutex
	client     *client.Client
	device     *tun.FileDevice
	packetConn net.PacketConn
	cancel     context.CancelFunc
	done       chan struct{}
	running    bool
	lastError  string
}

func NewEngine() *Engine { return &Engine{} }

// Start takes ownership of the established Android TUN descriptor and of an
// already-created UDP socket descriptor protected with VpnService.protect(fd).
// The token is the XXX-CORE UDP server credential, not an HTTP Custom payload.
func (e *Engine) Start(tunFD, udpFD, mtu int, host string, port int, serverName, token string, allowInsecure bool) error {
	e.mu.Lock()
	defer e.mu.Unlock()

	if e.running || e.client != nil {
		return errors.New("XXX-CORE UDP engine already started")
	}
	if tunFD < 0 || udpFD < 0 {
		return errors.New("valid TUN and protected UDP descriptors required")
	}
	if mtu < 576 || mtu > 65535 {
		closeFD(tunFD, "xxxcore-tun-invalid")
		closeFD(udpFD, "xxxcore-udp-invalid")
		return errors.New("invalid TUN MTU")
	}
	host = strings.TrimSpace(host)
	serverName = strings.TrimSpace(serverName)
	token = strings.TrimSpace(token)
	if host == "" || port < 1 || port > 65535 || token == "" {
		closeFD(tunFD, "xxxcore-tun-invalid")
		closeFD(udpFD, "xxxcore-udp-invalid")
		return errors.New("server host, valid port and UDP credential are required")
	}
	if serverName == "" {
		serverName = host
	}

	device, err := tun.NewFileDevice(uintptr(tunFD), mtu)
	if err != nil {
		closeFD(tunFD, "xxxcore-tun-invalid")
		closeFD(udpFD, "xxxcore-udp-invalid")
		return fmt.Errorf("wrap Android TUN: %w", err)
	}

	udpFile := os.NewFile(uintptr(udpFD), "xxxcore-protected-udp")
	if udpFile == nil {
		_ = device.Close()
		closeFD(udpFD, "xxxcore-udp-invalid")
		return errors.New("unable to wrap protected UDP descriptor")
	}
	packetConn, err := net.FilePacketConn(udpFile)
	_ = udpFile.Close() // FilePacketConn owns a duplicated descriptor.
	if err != nil {
		_ = device.Close()
		return fmt.Errorf("wrap protected UDP socket: %w", err)
	}

	remote, err := net.ResolveUDPAddr("udp", net.JoinHostPort(host, strconv.Itoa(port)))
	if err != nil {
		_ = packetConn.Close()
		_ = device.Close()
		return fmt.Errorf("resolve UDP server: %w", err)
	}
	tlsConfig, err := transport.ClientTLS(serverName)
	if err != nil {
		_ = packetConn.Close()
		_ = device.Close()
		return err
	}
	tlsConfig.InsecureSkipVerify = allowInsecure // Explicitly controlled by the user.

	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
	defer cancel()
	udpClient, err := client.DialWithPacketConn(ctx, packetConn, remote, tlsConfig, transport.DefaultQUICConfig(), token)
	if err != nil {
		_ = packetConn.Close()
		_ = device.Close()
		return fmt.Errorf("XXX-CORE UDP handshake: %w", err)
	}

	runCtx, runCancel := context.WithCancel(context.Background())
	e.client = udpClient
	e.device = device
	e.packetConn = packetConn
	e.cancel = runCancel
	e.done = make(chan struct{})
	e.running = true
	e.lastError = ""
	go func() {
		runErr := udpClient.RunTunnel(runCtx, device)
		e.mu.Lock()
		if runErr != nil && !errors.Is(runErr, context.Canceled) {
			e.lastError = runErr.Error()
		}
		e.running = false
		e.mu.Unlock()
		close(e.done)
	}()
	return nil
}

// Stop interrupts QUIC and TUN I/O and waits for the packet pumps to exit.
func (e *Engine) Stop() error {
	e.mu.Lock()
	if e.client == nil && e.device == nil && e.packetConn == nil {
		e.running = false
		e.mu.Unlock()
		return nil
	}
	cancel, c, d, pc, done := e.cancel, e.client, e.device, e.packetConn, e.done
	e.client, e.device, e.packetConn, e.cancel, e.done = nil, nil, nil, nil, nil
	e.running = false
	e.mu.Unlock()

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
