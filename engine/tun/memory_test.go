package tun

import (
	"bytes"
	"context"
	"testing"
	"time"
)

func TestMemoryDeviceBidirectional(t *testing.T) {
	device := NewMemoryDevice(4)
	defer device.Close()
	ctx, cancel := context.WithTimeout(context.Background(), time.Second)
	defer cancel()
	packet := []byte{0x45, 0, 0, 20}
	if err := device.InjectPacket(ctx, packet); err != nil {
		t.Fatal(err)
	}
	in, err := device.ReadPacket(ctx)
	if err != nil || !bytes.Equal(in, packet) {
		t.Fatalf("inbound packet mismatch: %v", err)
	}
	if err := device.WritePacket(ctx, packet); err != nil {
		t.Fatal(err)
	}
	out, err := device.ReceivePacket(ctx)
	if err != nil || !bytes.Equal(out, packet) {
		t.Fatalf("outbound packet mismatch: %v", err)
	}
}
