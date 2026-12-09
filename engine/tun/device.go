package tun

import (
	"context"
	"errors"
)

var (
	ErrDeviceClosed = errors.New("TUN device closed")
	ErrNotSupported = errors.New("TUN device not supported on this platform")
)

type Device interface {
	ReadPacket(ctx context.Context) ([]byte, error)
	WritePacket(ctx context.Context, packet []byte) error
	Close() error
}

type Config struct {
	Name string
	MTU  int
}

func (c Config) Validate() error {
	if c.Name == "" {
		return errors.New("TUN device name required")
	}
	if c.MTU < 576 || c.MTU > 65535 {
		return errors.New("invalid TUN MTU")
	}
	return nil
}
