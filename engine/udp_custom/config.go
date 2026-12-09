package udpcustom

import (
	"fmt"
	"net"
	"strconv"
	"strings"
	"time"
)

// Config is the normalized HTTP Custom-style UDP Custom profile.
// It describes the Hysteria-compatible connection settings only; it does not
// implement the Hysteria wire protocol or claim that an arbitrary server is compatible.
type Config struct {
	Server        string
	Ports         string
	Username      string
	Password      string
	SNI           string
	AutoSNI       bool
	AllowInsecure bool
	HopInterval   time.Duration
}

// Validate checks the fields shared by UDP Custom profiles and Hysteria
// multi-port addresses. Ports accepts comma-separated values and inclusive ranges.
func (c Config) Validate() error {
	host := strings.TrimSpace(c.Server)
	if host == "" {
		return fmt.Errorf("UDP Custom server is required")
	}
	if strings.ContainsAny(host, " /\\\t\r\n") {
		return fmt.Errorf("UDP Custom server must be a hostname or IP address")
	}
	if strings.HasPrefix(host, "[") && strings.HasSuffix(host, "]") {
		host = strings.TrimSuffix(strings.TrimPrefix(host, "["), "]")
	}
	if strings.Contains(host, ":") && net.ParseIP(host) == nil {
		return fmt.Errorf("invalid IPv6 server address")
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
	if strings.ContainsAny(c.SNI, " \t\r\n") {
		return fmt.Errorf("SNI must not contain whitespace")
	}
	if c.HopInterval != 0 && c.HopInterval < 5*time.Second {
		return fmt.Errorf("port hopping interval must be at least 5 seconds")
	}
	return nil
}

// ServerAddress returns the host:ports address expected by Hysteria clients.
func (c Config) ServerAddress() (string, error) {
	if err := c.Validate(); err != nil {
		return "", err
	}
	host := strings.Trim(strings.TrimSpace(c.Server), "[]")
	return net.JoinHostPort(host, strings.TrimSpace(c.Ports)), nil
}

// EffectiveSNI returns the explicit SNI, or the server hostname when AutoSNI
// is enabled. An empty result leaves hostname selection to the TLS client.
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
	for _, part := range strings.Split(value, ",") {
		part = strings.TrimSpace(part)
		if part == "" {
			return fmt.Errorf("empty item in UDP Custom port list")
		}
		bounds := strings.Split(part, "-")
		if len(bounds) > 2 {
			return fmt.Errorf("invalid UDP Custom port range %q", part)
		}
		start, err := strconv.Atoi(strings.TrimSpace(bounds[0]))
		if err != nil || start < 1 || start > 65535 {
			return fmt.Errorf("invalid UDP Custom port %q", bounds[0])
		}
		end := start
		if len(bounds) == 2 {
			end, err = strconv.Atoi(strings.TrimSpace(bounds[1]))
			if err != nil || end < start || end > 65535 {
				return fmt.Errorf("invalid UDP Custom port range %q", part)
			}
		}
	}
	return nil
}
