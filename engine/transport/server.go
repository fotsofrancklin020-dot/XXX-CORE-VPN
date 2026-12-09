package transport

import (
	"bufio"
	"context"
	"crypto/tls"
	"errors"
	"fmt"
	"strings"

	"github.com/fotsofrancklin020-dot/xxx-core-udp/protocol/v1"
	"github.com/fotsofrancklin020-dot/xxx-core-udp/session"
	"github.com/quic-go/quic-go"
)

type IPPacketHandler func(context.Context, *quic.Conn, v1.Packet) error

func ServerTLS(cert tls.Certificate) (*tls.Config, error) {
	if len(cert.Certificate) == 0 || cert.PrivateKey == nil {
		return nil, errors.New("valid server certificate required")
	}
	return &tls.Config{MinVersion: tls.VersionTLS13, Certificates: []tls.Certificate{cert}, NextProtos: []string{ALPN}}, nil
}

func ServeQUIC(ctx context.Context, addr string, tlsConfig *tls.Config, manager *session.Manager) error {
	return ServeQUICWithPacketHandler(ctx, addr, tlsConfig, manager, nil)
}

func ServeQUICWithPacketHandler(ctx context.Context, addr string, tlsConfig *tls.Config, manager *session.Manager, handler IPPacketHandler) error {
	if tlsConfig == nil {
		return errors.New("TLS configuration required")
	}
	if manager == nil {
		return errors.New("session manager required")
	}
	listener, err := quic.ListenAddr(addr, tlsConfig, DefaultQUICConfig())
	if err != nil {
		return err
	}
	defer listener.Close()
	for {
		conn, err := listener.Accept(ctx)
		if err != nil {
			if ctx.Err() != nil {
				return nil
			}
			return err
		}
		go handleQUICConnection(ctx, conn, manager, handler)
	}
}

func handleQUICConnection(ctx context.Context, conn *quic.Conn, manager *session.Manager, handler IPPacketHandler) {
	stream, err := conn.AcceptStream(ctx)
	if err != nil {
		conn.CloseWithError(0, "stream unavailable")
		return
	}
	defer stream.Close()
	scanner := bufio.NewScanner(stream)
	scanner.Buffer(make([]byte, 1024), 4096)
	if !scanner.Scan() {
		conn.CloseWithError(0, "authentication required")
		return
	}
	currentSession, err := manager.Authenticate(strings.TrimSpace(scanner.Text()))
	if err != nil {
		fmt.Fprintln(stream, "ERR AUTH")
		return
	}
	defer manager.Close(currentSession.ID)
	sessionID, err := v1.ParseSessionID(currentSession.ID)
	if err != nil {
		conn.CloseWithError(1, "invalid session ID")
		return
	}
	if _, err := fmt.Fprintf(stream, "OK %s\n", currentSession.ID); err != nil {
		return
	}
	go receiveQUICDatagrams(ctx, conn, sessionID, handler)
	for scanner.Scan() {
		switch strings.TrimSpace(scanner.Text()) {
		case "PING":
			if err := manager.KeepAlive(currentSession.ID); err != nil {
				fmt.Fprintln(stream, "ERR SESSION")
				return
			}
			if _, err := fmt.Fprintln(stream, "PONG"); err != nil {
				return
			}
		case "CLOSE":
			fmt.Fprintln(stream, "BYE")
			return
		default:
			if _, err := fmt.Fprintln(stream, "ERR COMMAND"); err != nil {
				return
			}
		}
	}
}

func receiveQUICDatagrams(ctx context.Context, conn *quic.Conn, expectedSessionID v1.SessionID, handler IPPacketHandler) {
	for {
		data, err := conn.ReceiveDatagram(ctx)
		if err != nil {
			return
		}
		packet, err := v1.DecodeIPPacket(data)
		if err != nil || packet.SessionID != expectedSessionID {
			continue
		}
		if handler != nil {
			if err := handler(ctx, conn, packet); err != nil {
				conn.CloseWithError(2, "IP packet handler failed")
				return
			}
		}
	}
}
