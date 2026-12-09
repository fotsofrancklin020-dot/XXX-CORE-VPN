package udpcustom

import (
	"bytes"
	"encoding/json"
	"fmt"
	"io"
)

// profileJSON is the explicit JSON boundary for UDP Custom profiles.
// It is intentionally separate from the xxx-core-udp token configuration.
type profileJSON struct {
	Server        string `json:"server"`
	Ports         string `json:"ports"`
	Username      string `json:"username"`
	Password      string `json:"password"`
	SNI           string `json:"sni"`
	AutoSNI       bool   `json:"auto_sni"`
	AllowInsecure bool   `json:"allow_insecure"`
}

// ParseConfigJSON parses and validates a UDP Custom profile without logging or
// returning credential values in errors. Unknown fields are rejected so a
// mismatched outbound (including xxx-core-udp) cannot be silently accepted.
func ParseConfigJSON(data []byte) (Config, error) {
	decoder := json.NewDecoder(bytes.NewReader(data))
	decoder.DisallowUnknownFields()

	var raw profileJSON
	if err := decoder.Decode(&raw); err != nil {
		return Config{}, fmt.Errorf("invalid UDP Custom profile: %w", err)
	}
	if err := decoder.Decode(new(any)); err != io.EOF {
		if err == nil {
			return Config{}, fmt.Errorf("invalid UDP Custom profile: multiple JSON values")
		}
		return Config{}, fmt.Errorf("invalid UDP Custom profile: %w", err)
	}

	cfg := Config{
		Server:        raw.Server,
		Ports:         raw.Ports,
		Username:      raw.Username,
		Password:      raw.Password,
		SNI:           raw.SNI,
		AutoSNI:       raw.AutoSNI,
		AllowInsecure: raw.AllowInsecure,
	}
	if err := cfg.Validate(); err != nil {
		return Config{}, fmt.Errorf("invalid UDP Custom profile: %w", err)
	}
	return cfg, nil
}
