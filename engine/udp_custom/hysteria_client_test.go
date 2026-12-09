package udpcustom

import (
	"net"
	"strings"

	"github.com/apernet/hysteria/extras/v2/transport/udphop"
	"testing"
)

type testSocketProtector struct {
	called bool
	allow  bool
}

func (p *testSocketProtector) Protect(_ int) bool {
	p.called = true
	return p.allow
}

func TestProtectedPacketConnFactoryRequiresProtector(t *testing.T) {
	factory := ProtectedPacketConnFactory{}
	if _, err := factory.New(&net.UDPAddr{IP: net.IPv4(127, 0, 0, 1), Port: 443}); err == nil {
		t.Fatal("expected missing Android socket protector to fail")
	}
}

func TestProtectedPacketConnFactoryProtectsSocket(t *testing.T) {
	protector := &testSocketProtector{allow: true}
	conn, err := (ProtectedPacketConnFactory{Protector: protector}).New(&net.UDPAddr{IP: net.IPv4(127, 0, 0, 1), Port: 443})
	if err != nil {
		t.Fatalf("New() returned error: %v", err)
	}
	if !protector.called {
		t.Fatal("Android socket protector was not called")
	}
	if err := conn.Close(); err != nil {
		t.Fatalf("Close() returned error: %v", err)
	}
}

func TestProtectedPacketConnFactoryRejectsUnprotectedSocket(t *testing.T) {
	protector := &testSocketProtector{allow: false}
	if _, err := (ProtectedPacketConnFactory{Protector: protector}).New(&net.UDPAddr{IP: net.IPv4(127, 0, 0, 1), Port: 443}); err == nil {
		t.Fatal("expected Android socket protection failure")
	}
	if !protector.called {
		t.Fatal("Android socket protector was not called")
	}
}

func TestPortHoppingPacketConnFactorySupportsPortRanges(t *testing.T) {
	addr, err := udphop.ResolveUDPHopAddr("127.0.0.1:1000-2000")
	if err != nil {
		t.Fatalf("ResolveUDPHopAddr() returned error: %v", err)
	}
	protector := &testSocketProtector{allow: true}
	conn, err := (PortHoppingPacketConnFactory{Protector: protector}).New(addr)
	if err != nil {
		t.Fatalf("New() returned error: %v", err)
	}
	if !protector.called {
		t.Fatal("Android socket protector was not called")
	}
	if err := conn.Close(); err != nil {
		t.Fatalf("Close() returned error: %v", err)
	}
}

func TestPortHoppingPacketConnFactoryRequiresUDPHopAddress(t *testing.T) {
	_, err := (PortHoppingPacketConnFactory{Protector: &testSocketProtector{allow: true}}).New(&net.UDPAddr{Port: 443})
	if err == nil {
		t.Fatal("expected non-UDPHop address to be rejected")
	}
}

func TestNewHysteriaClientRequiresVerifiedAuth(t *testing.T) {
	cfg := Config{
		Server:   "vpn.example.net",
		Ports:    "443",
		Username: "profile-user",
		Password: "profile-password",
	}
	_, _, err := NewHysteriaClient(cfg, "", &testSocketProtector{allow: true})
	if err == nil || !strings.Contains(err.Error(), "verified Hysteria authentication") {
		t.Fatalf("expected missing verified auth error, got %v", err)
	}
}
