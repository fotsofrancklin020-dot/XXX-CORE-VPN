package udpcustom

import (
	"bytes"
	"encoding/json"
	"fmt"
	"io"
)

// Profile is the decoded, non-encrypted HTTP Custom UDP Custom JSON payload.
// It models profile metadata and local restrictions; it does not define the
// remote authentication handshake or the UDP wire protocol.
type Profile struct {
	Config      Config
	Protections Protections
}

// Protections mirrors the optional local access restrictions stored beside
// the connection settings. ExpiryTime is a Unix timestamp in milliseconds.
type Protections struct {
	AccessMode                    string   `json:"accessMode"`
	ExpiryEnabled                 bool     `json:"expiryEnabled"`
	ExpiryTime                    int64    `json:"expiryTime,omitempty"`
	HWIDLockEnabled               bool     `json:"hwidLockEnabled"`
	HWIDs                         []string `json:"hwids"`
	LoginHWIDEnabled              bool     `json:"loginHwidEnabled"`
	MobileDataOnly                bool     `json:"mobileDataOnly"`
	BlockRoot                     bool     `json:"blockRoot"`
	ProviderLockEnabled           bool     `json:"providerLockEnabled"`
	ProviderCodes                 []string `json:"providerCodes"`
	Note                          string   `json:"note"`
	NoteEnabled                   bool     `json:"noteEnabled"`
	LoginHWIDAuthorizationRequired bool    `json:"loginHwidAuthorizationRequired"`
}

type profileEnvelope struct {
	Config      []profileConfigJSON `json:"config"`
	Protections Protections         `json:"protections"`
}

type profileConfigJSON struct {
	Name                 string `json:"name"`
	Protocol             string `json:"protocol"`
	Host                 string `json:"host"`
	Port                 uint16 `json:"port"`
	Username             string `json:"username"`
	Password             string `json:"password"`
	Mode                 string `json:"mode"`
	ServerAddress        string `json:"serverAddress"`
	ServerPort           string `json:"serverPort"`
	ServerPortExplicit   bool   `json:"serverPortExplicit"`
	SNI                  string `json:"sni"`
	Insecure             bool   `json:"insecure"`
	AutoSNI              bool   `json:"autoSni"`
	RXReceive            int    `json:"rxReceive"`
	TXTransfer           int    `json:"txTransfer"`
	RecvWindow           int    `json:"recvWindow"`
	UDPIdleTimeoutSeconds int   `json:"udpIdleTimeoutSeconds"`
	DisableMTUDiscovery  bool   `json:"disableMtuDiscovery"`
	Timeout              int   `json:"timeout"`
	MaxReconnect         int   `json:"max_reconnect"`
}

// ParseProfileJSON decodes the non-encrypted profile structure supplied by
// the user. It accepts exactly one UDP Custom entry and rejects other protocols.
func ParseProfileJSON(data []byte) (Profile, error) {
	decoder := json.NewDecoder(bytes.NewReader(data))
	decoder.DisallowUnknownFields()

	var raw profileEnvelope
	if err := decoder.Decode(&raw); err != nil {
		return Profile{}, fmt.Errorf("invalid UDP Custom profile: %w", err)
	}
	if err := decoder.Decode(new(any)); err != io.EOF {
		if err == nil {
			return Profile{}, fmt.Errorf("invalid UDP Custom profile: multiple JSON values")
		}
		return Profile{}, fmt.Errorf("invalid UDP Custom profile: %w", err)
	}
	if len(raw.Config) != 1 {
		return Profile{}, fmt.Errorf("UDP Custom profile must contain exactly one config entry")
	}

	entry := raw.Config[0]
	if entry.Protocol != "UDP Custom" {
		return Profile{}, fmt.Errorf("unsupported profile protocol")
	}
	if entry.Host == "" || entry.ServerPort == "" {
		return Profile{}, fmt.Errorf("UDP Custom host and server port are required")
	}
	if entry.Port == 0 {
		return Profile{}, fmt.Errorf("UDP Custom primary port must be between 1 and 65535")
	}
	if entry.Name != "" && entry.Name != entry.Host {
		// Names may be labels; do not require equality with the host.
	}
	cfg := Config{
		Server: entry.Host, Ports: entry.ServerPort,
		Username: entry.Username, Password: entry.Password,
		SNI: entry.SNI, AutoSNI: entry.AutoSNI, AllowInsecure: entry.Insecure,
	}
	if err := cfg.Validate(); err != nil {
		return Profile{}, fmt.Errorf("invalid UDP Custom profile: %w", err)
	}
	ranges, err := ParsePortRanges(entry.ServerPort)
	if err != nil {
		return Profile{}, fmt.Errorf("invalid UDP Custom profile: %w", err)
	}
	foundPrimaryPort := false
	for _, r := range ranges {
		if entry.Port >= r.First && entry.Port <= r.Last {
			foundPrimaryPort = true
			break
		}
	}
	if !foundPrimaryPort {
		return Profile{}, fmt.Errorf("UDP Custom primary port is outside the configured port range")
	}
	cfg.Mode = entry.Mode
	cfg.RXReceive = entry.RXReceive
	cfg.TXTransfer = entry.TXTransfer
	cfg.RecvWindow = entry.RecvWindow
	cfg.UDPIdleTimeoutSeconds = entry.UDPIdleTimeoutSeconds
	cfg.DisableMTUDiscovery = entry.DisableMTUDiscovery
	cfg.TimeoutSeconds = entry.Timeout
	cfg.MaxReconnect = entry.MaxReconnect

	return Profile{Config: cfg, Protections: raw.Protections}, nil
}
