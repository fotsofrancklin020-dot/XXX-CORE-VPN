package transport

import (
	"crypto/tls"
	"errors"
	"time"

	"github.com/quic-go/quic-go"
)

const ALPN = "xcore-udp/1"

func ClientTLS(serverName string) (*tls.Config, error) {
	if serverName == "" {
		return nil, errors.New("server name required")
	}
	return &tls.Config{MinVersion: tls.VersionTLS13, ServerName: serverName, NextProtos: []string{ALPN}}, nil
}

func DefaultQUICConfig() *quic.Config {
	return &quic.Config{MaxIdleTimeout: 30 * time.Second, KeepAlivePeriod: 10 * time.Second, EnableDatagrams: true}
}
