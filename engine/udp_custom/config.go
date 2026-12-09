package udpcustom

import (
	"fmt"
	"net"
	"strconv"
	"strings"
	"time"
)

// PortRange is one inclusive UDP destination-port interval.
type PortRange struct {
	First uint16
	Last  uint16
}

// ParsePortRanges converts a comma-separated port list into inclusive ranges.
func ParsePortRanges(value string) ([]PortRange, error) {
	value = strings.TrimSpace(value)
	if value == "" {
		return nil, fmt.Errorf("UDP Custom port or port range is required")
	}
	parts := strings.Split(value, ",")
	ranges := make([]PortRange, 0, len(parts))
	for _, part := range parts {
		part = strings.TrimSpace(part)
		if part == "" {
			return nil, fmt.Errorf("empty item in UDP Custom port list")
		}
		bounds := strings.Split(part, "-")
		if len(bounds) > 2 {
			return nil, fmt.Errorf("invalid UDP Custom port range %q", part)
		}
		first, err := parsePort(bounds[0])
		if err != nil {
			return nil, err
		}
		last := first
		if len(bounds) == 2 {
			last, err = parsePort(bounds[1])
			if err != nil || last < first {
				return nil, fmt.Errorf("invalid UDP Custom port range %q", part)
			}
		}
		ranges = append(ranges, PortRange{First: first, Last: last})
	}
	return ranges, nil
}

func parsePort(value string) (uint16, error) {
	value = strings.TrimSpace(value)
	if value == "" || strings.HasPrefix(value, "+") {
		return 0, fmt.Errorf("invalid UDP Custom port %q", value)
	}
	port, err := strconv.ParseUint(value, 10, 16)
	if err != nil || port == 0 {
		return 0, fmt.Errorf("invalid UDP Custom port %q", value)
	}
	return uint16(port), nil
}

// Config is the normalized UDP Custom profile. HopInterval is retained only
// for compatibility with early internal test profiles; it is not an HTTP
// Custom UDP Custom setting.
type Config struct {
	Server                  string
	Ports                   string
	Username                string
	Password                string
	SNI                     string
	AutoSNI                 bool
	AllowInsecure           bool
	HopInterval             time.Duration
	RXSpeedMbps             int
	TXSpeedMbps             int
	ReceiveWindow           int
	UDPIdleTimeout          time.Duration
	DisablePathMTUDiscovery bool
}

// Validate checks host, port-union, credentials, TLS and optional transport settings.
func (c Config) Validate() error {
	host := strings.TrimSpace(c.Server)
	if host == "" {
		return fmt.Errorf("UDP Custom server is required")
	}
	if strings.HasPrefix(host, "[") || strings.HasSuffix(host, "]") {
		if !(strings.HasPrefix(host, "[") && strings.HasSuffix(host, "]")) {
			return fmt.Errorf("invalid bracketed server address")
		}
		host = strings.TrimSuffix(strings.TrimPrefix(host, "["), "]")
		if net.ParseIP(host) == nil || !strings.Contains(host, ":") {
			return fmt.Errorf("brackets are only valid around an IPv6 address")
		}
	}
	if err := validateServerHost(host); err != nil {
		return err
	}
	if strings.TrimSpace(c.Ports) == "" {
		return fmt.Errorf("UDP Custom port or port range is required")
	}
	if err := validatePorts(c.Ports); err != nil {
		return err
	}
	if strings.TrimSpace(c.Username) == "" || c.Password == "" {
		return fmt.Errorf("UDP Custom username and password are required")
	}
	if strings.ContainsAny(c.SNI, " \t\r\n/\\") {
		return fmt.Errorf("SNI must be a hostname without whitespace or path separators")
	}
	if c.SNI != "" {
		if err := validateServerHost(c.SNI); err != nil {
			return fmt.Errorf("invalid SNI: %w", err)
		}
	}
	if c.HopInterval != 0 && c.HopInterval < 5*time.Second {
		return fmt.Errorf("port hopping interval must be at least 5 seconds")
	}
	if c.RXSpeedMbps != 0 && (c.RXSpeedMbps < 1 || c.RXSpeedMbps > 100000) {
		return fmt.Errorf("UDP Custom receive speed must be between 1 and 100000 Mbps")
	}
	if c.TXSpeedMbps != 0 && (c.TXSpeedMbps < 1 || c.TXSpeedMbps > 100000) {
		return fmt.Errorf("UDP Custom transmit speed must be between 1 and 100000 Mbps")
	}
	if c.ReceiveWindow != 0 && (c.ReceiveWindow < 1 || c.ReceiveWindow > 256) {
		return fmt.Errorf("UDP Custom receive window must be between 1 and 256")
	}
	if c.UDPIdleTimeout != 0 && (c.UDPIdleTimeout < 5*time.Second || c.UDPIdleTimeout > 600*time.Second) {
		return fmt.Errorf("UDP Custom UDP idle timeout must be between 5 and 600 seconds")
	}
	return nil
}

func validateServerHost(host string) error {
	if host == "" || strings.ContainsAny(host, " \t\r\n/\\@") {
		return fmt.Errorf("UDP Custom server must be a hostname or IP address")
	}
	if strings.Contains(host, ":") {
		if net.ParseIP(host) == nil {
			return fmt.Errorf("invalid IPv6 server address")
		}
		return nil
	}
	if net.ParseIP(host) != nil {
		return nil
	}
	name := strings.TrimSuffix(host, ".")
	if len(name) == 0 || len(name) > 253 {
		return fmt.Errorf("invalid server hostname")
	}
	allNumeric := true
	for _, r := range name {
		if (r < '0' || r > '9') && r != '.' {
			allNumeric = false
		}
	}
	if allNumeric {
		return fmt.Errorf("invalid IPv4 server address")
	}
	for _, label := range strings.Split(name, ".") {
		if len(label) == 0 || len(label) > 63 || label[0] == '-' || label[len(label)-1] == '-' {
			return fmt.Errorf("invalid server hostname")
		}
		for _, r := range label {
			if !((r >= 'a' && r <= 'z') || (r >= 'A' && r <= 'Z') || (r >= '0' && r <= '9') || r == '-') {
				return fmt.Errorf("invalid server hostname")
			}
		}
	}
	return nil
}

// ServerAddress returns host:port-union notation for the UDP port-hopping adapter.
func (c Config) ServerAddress() (string, error) {
	if err := c.Validate(); err != nil {
		return "", err
	}
	host := strings.Trim(strings.TrimSpace(c.Server), "[]")
	return net.JoinHostPort(host, strings.TrimSpace(c.Ports)), nil
}

// EffectiveSNI returns explicit SNI, or the server host when AutoSNI is enabled.
func (c Config) EffectiveSNI() string {
	if sni := strings.TrimSpace(c.SNI); sni != "" {
		return sni
	}
	if c.AutoSNI {
		return strings.Trim(strings.TrimSpace(c.Server), "[]")
	}
	return ""
}

func validatePorts(value string) error {
	_, err := ParsePortRanges(value)
	return err
}

// WithDefaults applies the documented HTTP Custom UDP Custom defaults.
func (c Config) WithDefaults() Config {
	if strings.TrimSpace(c.Ports) == "" {
		c.Ports = "443"
	}
	if c.RXSpeedMbps == 0 {
		c.RXSpeedMbps = 50
	}
	if c.TXSpeedMbps == 0 {
		c.TXSpeedMbps = 10
	}
	if c.ReceiveWindow == 0 {
		c.ReceiveWindow = 2
	}
	if c.UDPIdleTimeout == 0 {
		c.UDPIdleTimeout = 30 * time.Second
	}
	return c
}
