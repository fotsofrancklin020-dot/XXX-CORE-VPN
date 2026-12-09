package session

import (
	"testing"
	"time"
)

func TestSessionLifecycle(t *testing.T) {
	manager, err := NewManager("test-token", time.Minute)
	if err != nil {
		t.Fatal(err)
	}
	s, err := manager.Authenticate("test-token")
	if err != nil {
		t.Fatal(err)
	}
	if len(s.ID) != 32 {
		t.Fatalf("expected 128-bit session ID, got %q", s.ID)
	}
	if err := manager.KeepAlive(s.ID); err != nil {
		t.Fatal(err)
	}
	if manager.ActiveCount() != 1 {
		t.Fatal("expected one active session")
	}
	manager.Close(s.ID)
	if manager.ActiveCount() != 0 {
		t.Fatal("expected closed session")
	}
}
