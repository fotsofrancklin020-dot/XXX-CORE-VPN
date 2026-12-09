package client

import (
	"context"
	"errors"
	"fmt"

	"github.com/fotsofrancklin020-dot/xxx-core-udp/tun"
)

type TrafficStats struct {
	UploadBytes   uint64
	DownloadBytes uint64
}

func (c *Client) Stats() TrafficStats {
	if c == nil {
		return TrafficStats{}
	}
	return TrafficStats{
		UploadBytes: c.uploadBytes.Load(),
		DownloadBytes: c.downloadBytes.Load(),
	}
}

// RunTunnel pumps IPv4/IPv6 packets between the Android/Linux TUN device
// and the authenticated QUIC session. It takes ownership of device and closes
// it on every exit so a blocked TUN read is interrupted. It does not configure
// server routing.
func (c *Client) RunTunnel(ctx context.Context, device tun.Device) error {
	if c == nil || c.conn == nil {
		return errors.New("client not connected")
	}
	if device == nil {
		return errors.New("TUN device required")
	}
	if ctx == nil {
		return errors.New("context required")
	}

	runCtx, cancel := context.WithCancel(ctx)
	defer cancel()
	defer device.Close()
	defer c.Abort() // unblock the QUIC receive pump whenever either side exits
	errs := make(chan error, 2)

	go func() {
		for {
			packet, err := device.ReadPacket(runCtx)
			if err != nil {
				errs <- fmt.Errorf("read TUN: %w", err)
				return
			}
			if len(packet) == 0 {
				continue
			}
			if err := c.SendIPPacket(c.sequence.Add(1), packet); err != nil {
				errs <- fmt.Errorf("send QUIC datagram: %w", err)
				return
			}
		}
	}()

	go func() {
		for {
			packet, err := c.ReceiveIPPacket(runCtx)
			if err != nil {
				errs <- fmt.Errorf("receive QUIC datagram: %w", err)
				return
			}
			if err := device.WritePacket(runCtx, packet.Payload); err != nil {
				errs <- fmt.Errorf("write TUN: %w", err)
				return
			}
		}
	}()

	select {
	case err := <-errs:
		cancel()
		if ctx.Err() != nil {
			return ctx.Err()
		}
		return err
	case <-ctx.Done():
		return ctx.Err()
	}
}
