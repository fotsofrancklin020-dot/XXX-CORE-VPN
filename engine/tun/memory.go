package tun

import (
	"context"
	"errors"
	"sync"
)

type MemoryDevice struct {
	inbound  chan []byte
	outbound chan []byte
	done     chan struct{}
	once     sync.Once
}

func NewMemoryDevice(buffer int) *MemoryDevice {
	if buffer < 1 {
		buffer = 64
	}
	return &MemoryDevice{inbound: make(chan []byte, buffer), outbound: make(chan []byte, buffer), done: make(chan struct{})}
}

func (d *MemoryDevice) InjectPacket(ctx context.Context, packet []byte) error {
	if len(packet) == 0 {
		return errors.New("empty packet")
	}
	data := append([]byte(nil), packet...)
	select {
	case <-d.done:
		return ErrDeviceClosed
	case <-ctx.Done():
		return ctx.Err()
	case d.inbound <- data:
		return nil
	}
}

func (d *MemoryDevice) ReadPacket(ctx context.Context) ([]byte, error) {
	select {
	case <-d.done:
		return nil, ErrDeviceClosed
	case <-ctx.Done():
		return nil, ctx.Err()
	case packet := <-d.inbound:
		return packet, nil
	}
}

func (d *MemoryDevice) WritePacket(ctx context.Context, packet []byte) error {
	if len(packet) == 0 {
		return errors.New("empty packet")
	}
	data := append([]byte(nil), packet...)
	select {
	case <-d.done:
		return ErrDeviceClosed
	case <-ctx.Done():
		return ctx.Err()
	case d.outbound <- data:
		return nil
	}
}

func (d *MemoryDevice) ReceivePacket(ctx context.Context) ([]byte, error) {
	select {
	case <-d.done:
		return nil, ErrDeviceClosed
	case <-ctx.Done():
		return nil, ctx.Err()
	case packet := <-d.outbound:
		return packet, nil
	}
}

func (d *MemoryDevice) Close() error {
	d.once.Do(func() { close(d.done) })
	return nil
}
