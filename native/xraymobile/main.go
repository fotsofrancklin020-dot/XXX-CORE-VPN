// Package xraymobile exposes the Xray-core TUN engine to Android through gomobile.
// This adapter is original XXX-CORE glue code; Xray-core remains MPL-2.0.
package xraymobile

import (
	"fmt"
	"strings"
	"sync"
	"syscall"
	"os"
	"strconv"

	"github.com/xtls/xray-core/core"
	"github.com/xtls/xray-core/features/stats"
	"github.com/xtls/xray-core/infra/conf/serial"
	_ "github.com/xtls/xray-core/main/distro/all"
	"github.com/xtls/xray-core/transport/internet"
)

// SocketProtector is implemented by Android using VpnService.protect(fd).
// A false result aborts the connection instead of allowing a possible TUN loop.
type SocketProtector interface {
	Protect(fd int32) bool
}

var (
	protectorMu sync.RWMutex
	activeProtector SocketProtector
	registerOnce sync.Once
	registerErr error
)

// Engine owns one Xray-core instance.
type Engine struct {
	mu sync.Mutex
	instance *core.Instance
	running bool
}

// NewEngine creates an engine and registers the Android socket-protection hook.
func NewEngine(protector SocketProtector) (*Engine, error) {
	if protector == nil {
		return nil, fmt.Errorf("Android socket protector is required")
	}
	protectorMu.Lock()
	activeProtector = protector
	protectorMu.Unlock()

	registerOnce.Do(func() {
		registerErr = internet.RegisterDialerController(func(network, address string, raw syscall.RawConn) error {
			var protectErr error
			controlErr := raw.Control(func(fd uintptr) {
				protectorMu.RLock()
				p := activeProtector
				protectorMu.RUnlock()
				if p == nil || !p.Protect(int32(fd)) {
					protectErr = fmt.Errorf("VpnService.protect failed for %s socket to %s", network, address)
				}
			})
			if controlErr != nil {
				return controlErr
			}
			return protectErr
		})
	})
	if registerErr != nil {
		return nil, fmt.Errorf("register Android socket protection: %w", registerErr)
	}
	return &Engine{}, nil
}

// Start starts Xray using a JSON configuration with a TUN inbound.
// The Android ParcelFileDescriptor must remain open until Stop returns.
func (e *Engine) Start(configJSON string, tunFD int32) error {
	e.mu.Lock()
	defer e.mu.Unlock()

	if e.running {
		return fmt.Errorf("XXX-CORE Xray engine is already running")
	}
	if tunFD <= 0 {
		return fmt.Errorf("invalid Android TUN file descriptor")
	}
	if strings.TrimSpace(configJSON) == "" {
		return fmt.Errorf("empty Xray configuration")
	}
	if err := os.Setenv("xray.tun.fd", strconv.FormatInt(int64(tunFD), 10)); err != nil {
		return fmt.Errorf("set Xray TUN descriptor: %w", err)
	}

	config, err := serial.LoadJSONConfig(strings.NewReader(configJSON))
	if err != nil {
		return fmt.Errorf("parse Xray configuration: %w", err)
	}
	instance, err := core.New(config)
	if err != nil {
		return fmt.Errorf("initialize Xray: %w", err)
	}
	if err = instance.Start(); err != nil {
		_ = instance.Close()
		return fmt.Errorf("start Xray: %w", err)
	}

	e.instance = instance
	e.running = true
	return nil
}

// Stop stops Xray and releases its duplicated TUN descriptor.
func (e *Engine) Stop() error {
	e.mu.Lock()
	defer e.mu.Unlock()

	if e.instance == nil {
		e.running = false
		return nil
	}
	err := e.instance.Close()
	e.instance = nil
	e.running = false
	return err
}

// IsRunning reports the actual Xray instance lifecycle state.
func (e *Engine) IsRunning() bool {
	e.mu.Lock()
	defer e.mu.Unlock()
	return e.running && e.instance != nil
}

// trafficStats reads inbound uplink/downlink counters.
func (e *Engine) trafficStats() (int64, int64) {
	e.mu.Lock()
	defer e.mu.Unlock()
	if !e.running || e.instance == nil {
		return 0, 0
	}
	manager, ok := e.instance.GetFeature(stats.ManagerType()).(stats.Manager)
	if !ok || manager == nil {
		return 0, 0
	}
	up := manager.GetCounter("inbound>>>xxx-tun>>>traffic>>>uplink")
	down := manager.GetCounter("inbound>>>xxx-tun>>>traffic>>>downlink")
	var upValue, downValue int64
	if up != nil {
		upValue = up.Value()
	}
	if down != nil {
		downValue = down.Value()
	}
	return upValue, downValue
}

// UplinkBytes returns the current inbound uplink byte counter.
func (e *Engine) UplinkBytes() int64 {
	up, _ := e.trafficStats()
	return up
}

// DownlinkBytes returns the current inbound downlink byte counter.
func (e *Engine) DownlinkBytes() int64 {
	_, down := e.trafficStats()
	return down
}
