package tun

import (
	"context"
	"os"
	"testing"
	"time"
	"syscall"
)

func TestNewFileDeviceRejectsInvalidMTU(t *testing.T) {
	if _, err := NewFileDevice(0, 100); err == nil {
		t.Fatal("expected invalid MTU error")
	}
}

func TestFileDeviceReadsAndWritesPacket(t *testing.T) {
	readFD, writeFD, err := os.Pipe()
	if err != nil { t.Fatal(err) }
	dupFD, err := syscall.Dup(int(readFD.Fd()))
	if err != nil { t.Fatal(err) }
	device, err := NewFileDevice(uintptr(dupFD), 1500)
	if err != nil { t.Fatal(err) }
	_ = readFD.Close()
	defer device.Close()

	want := []byte{0x45, 0x00, 0x00, 0x14}
	go func() { _, _ = writeFD.Write(want) }()
	ctx, cancel := context.WithTimeout(context.Background(), time.Second)
	defer cancel()
	got, err := device.ReadPacket(ctx)
	if err != nil { t.Fatal(err) }
	if len(got) != len(want) {
		t.Fatalf("read %d bytes, want %d", len(got), len(want))
	}
	_ = writeFD.Close()
}

func TestFileDeviceWritePacket(t *testing.T) {
	readFD, writeFD, err := os.Pipe()
	if err != nil { t.Fatal(err) }
	dupFD, err := syscall.Dup(int(writeFD.Fd()))
	if err != nil { t.Fatal(err) }
	device, err := NewFileDevice(uintptr(dupFD), 1500)
	if err != nil { t.Fatal(err) }
	_ = writeFD.Close()
	defer device.Close()

	want := []byte{0x60, 0x00, 0x00, 0x00}
	if err := device.WritePacket(context.Background(), want); err != nil {
		t.Fatal(err)
	}
	got := make([]byte, len(want))
	if _, err := readFD.Read(got); err != nil { t.Fatal(err) }
	_ = readFD.Close()
	for i := range want {
		if got[i] != want[i] { t.Fatalf("packet mismatch at byte %d", i) }
	}
}
