package udpcustom

import (
	"testing"
)

func TestValidateAcceptsPortListsAndRanges(t *testing.T) {
	tests := []Config{
		{Server: "vpn.example.net", Ports: "443", Username: "user", Password: "pass"},
		{Server: "173.214.164.104", Ports: "1-65535", Username: "user", Password: "pass"},
		{Server: "[2001:db8::1]", Ports: "443,8443-9000", Username: "user", Password: "pass"},
	}
	for _, cfg := range tests {
		if err := cfg.Validate(); err != nil {
			t.Errorf("Validate(%+v) returned error: %v", cfg, err)
		}
	}
}

func TestValidateRejectsInvalidProfiles(t *testing.T) {
	tests := []Config{
		{Ports: "443", Username: "user", Password: "pass"},
		{Server: "vpn.example.net/path", Ports: "443", Username: "user", Password: "pass"},
		{Server: "999.999.999.999", Ports: "443", Username: "user", Password: "pass"},
		{Server: "-bad.example", Ports: "443", Username: "user", Password: "pass"},
		{Server: "[vpn.example.net]", Ports: "443", Username: "user", Password: "pass"},
		{Server: "vpn.example.net", Ports: "0", Username: "user", Password: "pass"},
		{Server: "vpn.example.net", Ports: "9000-8000", Username: "user", Password: "pass"},
		{Server: "vpn.example.net", Ports: "443,,8443", Username: "user", Password: "pass"},
		{Server: "vpn.example.net", Ports: "443", Username: "", Password: "pass"},
		{Server: "vpn.example.net", Ports: "443", Username: "user", Password: ""},
		{Server: "vpn.example.net", Ports: "443", Username: "user", Password: "pass", SNI: "bad sni"},
		{Server: "vpn.example.net", Ports: "443", Username: "user", Password: "pass", SNI: "bad/name"},
	}
	for _, cfg := range tests {
		if err := cfg.Validate(); err == nil {
			t.Errorf("Validate(%+v) expected an error", cfg)
		}
	}
}

func TestEffectiveSNI(t *testing.T) {
	cfg := Config{Server: "vpn.example.net", AutoSNI: true}
	if got := cfg.EffectiveSNI(); got != "vpn.example.net" {
		t.Fatalf("EffectiveSNI() = %q, want server hostname", got)
	}
	cfg.SNI = "front.example.net"
	if got := cfg.EffectiveSNI(); got != "front.example.net" {
		t.Fatalf("EffectiveSNI() = %q, want explicit SNI", got)
	}
	cfg.SNI = ""
	cfg.AutoSNI = false
	if got := cfg.EffectiveSNI(); got != "" {
		t.Fatalf("EffectiveSNI() = %q, want empty", got)
	}
}

func TestServerAddress(t *testing.T) {
	cfg := Config{Server: "2001:db8::1", Ports: "443-445", Username: "u", Password: "p"}
	got, err := cfg.ServerAddress()
	if err != nil {
		t.Fatal(err)
	}
	if got != "[2001:db8::1]:443-445" {
		t.Fatalf("ServerAddress() = %q", got)
	}
}

func TestParsePortRanges(t *testing.T) {
	got, err := ParsePortRanges("1-65535,443,8443-8445")
	if err != nil {
		t.Fatal(err)
	}
	want := []PortRange{{First: 1, Last: 65535}, {First: 443, Last: 443}, {First: 8443, Last: 8445}}
	if len(got) != len(want) {
		t.Fatalf("ParsePortRanges returned %d ranges, want %d", len(got), len(want))
	}
	for i := range want {
		if got[i] != want[i] {
			t.Errorf("range[%d] = %+v, want %+v", i, got[i], want[i])
		}
	}
}

func TestParsePortRangesRejectsMalformedInput(t *testing.T) {
	for _, input := range []string{"", "0", "65536", "9-8", "1-", "-2", "1,,2", "1-2-3", "+80"} {
		if _, err := ParsePortRanges(input); err == nil {
			t.Errorf("ParsePortRanges(%q) expected error", input)
		}
	}
}

func TestSinglePortAddress(t *testing.T) {
	cfg := Config{Server: "[2001:db8::1]", Ports: "443", Username: "u", Password: "p"}
	got, err := cfg.SinglePortAddress()
	if err != nil {
		t.Fatal(err)
	}
	if got != "[2001:db8::1]:443" {
		t.Fatalf("SinglePortAddress() = %q", got)
	}
}

func TestSinglePortAddressRejectsPortListsAndRanges(t *testing.T) {
	for _, ports := range []string{"443,8443", "1000-2000", "1-65535"} {
		cfg := Config{Server: "173.214.164.104", Ports: ports, Username: "u", Password: "p"}
		if _, err := cfg.SinglePortAddress(); err == nil {
			t.Errorf("SinglePortAddress() accepted unsupported ports %q", ports)
		}
	}
}

func TestValidateRejectsNegativeTuningValues(t *testing.T) {
	base := Config{Server: "vpn.example.net", Ports: "443", Username: "user", Password: "pass"}
	tests := []Config{
		{Server: base.Server, Ports: base.Ports, Username: base.Username, Password: base.Password, RXReceive: -1},
		{Server: base.Server, Ports: base.Ports, Username: base.Username, Password: base.Password, TXTransfer: -1},
		{Server: base.Server, Ports: base.Ports, Username: base.Username, Password: base.Password, RecvWindow: -1},
		{Server: base.Server, Ports: base.Ports, Username: base.Username, Password: base.Password, UDPIdleTimeoutSeconds: -1},
		{Server: base.Server, Ports: base.Ports, Username: base.Username, Password: base.Password, TimeoutSeconds: -1},
		{Server: base.Server, Ports: base.Ports, Username: base.Username, Password: base.Password, MaxReconnect: -1},
	}
	for _, cfg := range tests {
		if err := cfg.Validate(); err == nil {
			t.Errorf("Validate(%+v) expected negative tuning value error", cfg)
		}
	}
}
