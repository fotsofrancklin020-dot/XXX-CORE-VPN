package client

import (
	"bufio"
	"context"
	"crypto/tls"
	"errors"
	"fmt"
	"net"
	"strings"
	"sync/atomic"

	"github.com/fotsofrancklin020-dot/xxx-core-udp/protocol/v1"
	"github.com/quic-go/quic-go"
)

type Client struct {
	conn   *quic.Conn
	stream *quic.Stream
	reader *bufio.Reader
	ID     string
	uploadBytes atomic.Uint64
	downloadBytes atomic.Uint64
	sequence atomic.Uint32
}

func Dial(ctx context.Context, addr string, tlsConfig *tls.Config, quicConfig *quic.Config, token string) (*Client, error) {
	if addr == "" {
		return nil, errors.New("server address required")
	}
	if tlsConfig == nil {
		return nil, errors.New("TLS configuration required")
	}
	if token == "" {
		return nil, errors.New("authentication token required")
	}
	conn, err := quic.DialAddr(ctx, addr, tlsConfig, quicConfig)
	if err != nil {
		return nil, fmt.Errorf("QUIC connection: %w", err)
	}
	return authenticate(ctx, conn, token)
}

// DialWithPacketConn dials through a caller-provided UDP PacketConn.
// Android callers can create the UDP socket, call VpnService.protect(fd),
// and then pass the protected socket here. The caller retains ownership of
// packetConn and must keep it open for the lifetime of the QUIC connection.
func DialWithPacketConn(ctx context.Context, packetConn net.PacketConn, remoteAddr net.Addr, tlsConfig *tls.Config, quicConfig *quic.Config, token string) (*Client, error) {
	if packetConn == nil {
		return nil, errors.New("UDP packet connection required")
	}
	if remoteAddr == nil {
		return nil, errors.New("server address required")
	}
	if tlsConfig == nil {
		return nil, errors.New("TLS configuration required")
	}
	if token == "" {
		return nil, errors.New("authentication token required")
	}
	conn, err := quic.Dial(ctx, packetConn, remoteAddr, tlsConfig, quicConfig)
	if err != nil {
		return nil, fmt.Errorf("QUIC connection: %w", err)
	}
	return authenticate(ctx, conn, token)
}

func authenticate(ctx context.Context, conn *quic.Conn, token string) (*Client, error) {
	stream, err := conn.OpenStreamSync(ctx)
	if err != nil {
		conn.CloseWithError(1, "stream unavailable")
		return nil, err
	}
	reader := bufio.NewReader(stream)
	if _, err := fmt.Fprintln(stream, token); err != nil {
		conn.CloseWithError(1, "authentication failed")
		return nil, err
	}
	response, err := reader.ReadString('\n')
	if err != nil {
		conn.CloseWithError(1, "authentication response failed")
		return nil, err
	}
	response = strings.TrimSpace(response)
	if !strings.HasPrefix(response, "OK ") {
		conn.CloseWithError(1, "authentication rejected")
		return nil, fmt.Errorf("server rejected authentication: %s", response)
	}
	id := strings.TrimSpace(strings.TrimPrefix(response, "OK "))
	if _, err := v1.ParseSessionID(id); err != nil {
		conn.CloseWithError(1, "invalid session ID")
		return nil, err
	}
	return &Client{conn: conn, stream: stream, reader: reader, ID: id}, nil
}

func (c *Client) SendIPPacket(sequence uint32, data []byte) error {
	if c == nil || c.conn == nil {
		return errors.New("client not connected")
	}
	sessionID, err := v1.ParseSessionID(c.ID)
	if err != nil {
		return err
	}
	encoded, err := v1.EncodeIPPacket(sessionID, sequence, data)
	if err != nil {
		return err
	}
	if err := c.conn.SendDatagram(encoded); err != nil { return err }
	c.uploadBytes.Add(uint64(len(data)))
	return nil
}

func (c *Client) ReceiveIPPacket(ctx context.Context) (v1.Packet, error) {
	if c == nil || c.conn == nil {
		return v1.Packet{}, errors.New("client not connected")
	}
	expectedID, err := v1.ParseSessionID(c.ID)
	if err != nil {
		return v1.Packet{}, err
	}
	data, err := c.conn.ReceiveDatagram(ctx)
	if err != nil {
		return v1.Packet{}, err
	}
	packet, err := v1.DecodeIPPacket(data)
	if err != nil {
		return v1.Packet{}, err
	}
	if packet.SessionID != expectedID {
		return v1.Packet{}, errors.New("session ID mismatch")
	}
	c.downloadBytes.Add(uint64(len(packet.Payload)))
	return packet, nil
}

func (c *Client) Ping() error {
	if c == nil || c.stream == nil {
		return errors.New("client not connected")
	}
	if _, err := fmt.Fprintln(c.stream, "PING"); err != nil {
		return err
	}
	response, err := c.reader.ReadString('\n')
	if err != nil {
		return err
	}
	if strings.TrimSpace(response) != "PONG" {
		return fmt.Errorf("unexpected server response: %s", strings.TrimSpace(response))
	}
	return nil
}

func (c *Client) Close() error {
	if c == nil || c.stream == nil || c.conn == nil {
		return nil
	}
	_, writeErr := fmt.Fprintln(c.stream, "CLOSE")
	response, readErr := c.reader.ReadString('\n')
	if readErr == nil && strings.TrimSpace(response) != "BYE" {
		readErr = fmt.Errorf("unexpected close response: %s", strings.TrimSpace(response))
	}
	_ = c.stream.Close()
	_ = c.conn.CloseWithError(0, "client closed")
	c.stream = nil
	c.conn = nil
	if writeErr != nil {
		return writeErr
	}
	return readErr
}


// Abort closes the QUIC connection immediately without waiting for the
// application-level CLOSE acknowledgement. It is safe during cancellation.
func (c *Client) Abort() error {
	if c == nil || c.conn == nil {
		return nil
	}
	err := c.conn.CloseWithError(0, "client stopped")
	c.stream = nil
	c.conn = nil
	c.reader = nil
	return err
}
