package tun

import (
	"context"
	"errors"
	"fmt"
	"io"
	"os"
	"sync"
)

// FileDevice adapts an already-established OS TUN file descriptor to Device.
// The caller transfers ownership of fd to this device; Close closes it.
// Android callers should pass the descriptor returned by
// ParcelFileDescriptor.detachFd().
type FileDevice struct {
	file *os.File
	mtu  int
	once sync.Once
	err  error
}

// NewFileDevice takes ownership of fd. mtu must match the configured TUN MTU.
func NewFileDevice(fd uintptr, mtu int) (*FileDevice, error) {
	if fd == ^uintptr(0) {
		return nil, errors.New("valid TUN file descriptor required")
	}
	if mtu < 576 || mtu > 65535 {
		return nil, errors.New("invalid TUN MTU")
	}
	file := os.NewFile(fd, "xxxcore-tun")
	if file == nil {
		return nil, errors.New("unable to wrap TUN file descriptor")
	}
	return &FileDevice{file: file, mtu: mtu}, nil
}

// ReadPacket reads one IP packet. Close must be called to interrupt a blocked
// read when the owning tunnel is cancelled.
func (d *FileDevice) ReadPacket(ctx context.Context) ([]byte, error) {
	if d == nil || d.file == nil {
		return nil, ErrDeviceClosed
	}
	if err := ctx.Err(); err != nil {
		return nil, err
	}
	buffer := make([]byte, d.mtu+1)
	n, err := d.file.Read(buffer)
	if err != nil {
		return nil, err
	}
	if n == 0 {
		return nil, io.EOF
	}
	if n > d.mtu {
		return nil, fmt.Errorf("TUN packet exceeds MTU: %d > %d", n, d.mtu)
	}
	return buffer[:n], nil
}

// WritePacket writes one complete IP packet to the TUN descriptor.
func (d *FileDevice) WritePacket(ctx context.Context, packet []byte) error {
	if d == nil || d.file == nil {
		return ErrDeviceClosed
	}
	if err := ctx.Err(); err != nil {
		return err
	}
	if len(packet) == 0 {
		return errors.New("empty packet")
	}
	if len(packet) > d.mtu {
		return fmt.Errorf("TUN packet exceeds MTU: %d > %d", len(packet), d.mtu)
	}
	n, err := d.file.Write(packet)
	if err != nil {
		return err
	}
	if n != len(packet) {
		return io.ErrShortWrite
	}
	return nil
}

// Close releases the transferred descriptor and is safe to call repeatedly.
func (d *FileDevice) Close() error {
	if d == nil {
		return nil
	}
	d.once.Do(func() {
		if d.file != nil {
			d.err = d.file.Close()
		}
	})
	return d.err
}
