package client

import (
	"context"
	"errors"
	"sync/atomic"

	"github.com/fotsofrancklin020-dot/xxx-core-udp/protocol/v1"
	"github.com/fotsofrancklin020-dot/xxx-core-udp/tun"
)

func (c *Client) RunTunnel(ctx context.Context, device tun.Device) error {
	if c == nil || c.conn == nil {
		return errors.New("client not connected")
	}
	if device == nil {
		return errors.New("TUN device required")
	}

	tunnelCtx, cancel := context.WithCancel(ctx)
	defer cancel()

	results := make(chan error, 2)
	var sequence atomic.Uint32

	go func() {
		for {
			packet, err := device.ReadPacket(tunnelCtx)
			if err != nil {
				results <- err
				return
			}
			if err := c.SendIPPacket(sequence.Add(1), packet); err != nil {
				results <- err
				return
			}
		}
	}()

	go func() {
		for {
			packet, err := c.ReceiveIPPacket(tunnelCtx)
			if err != nil {
				results <- err
				return
			}
			if err := device.WritePacket(tunnelCtx, packet.Payload); err != nil {
				results <- err
				return
			}
		}
	}()

	firstErr := <-results
	cancel()
	secondErr := <-results

	if ctx.Err() != nil {
		return ctx.Err()
	}
	if firstErr != nil && !errors.Is(firstErr, context.Canceled) {
		return firstErr
	}
	if secondErr != nil && !errors.Is(secondErr, context.Canceled) {
		return secondErr
	}
	return nil
}

var _ = v1.ProtocolName
