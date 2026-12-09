package udpcustom

import (
	"strings"
	"testing"
)

func TestParseConfigJSON(t *testing.T) {
	input := `{
		"server":"173.214.164.104",
		"ports":"1-65535",
		"username":"sample-user",
		"password":"sample-secret",
		"sni":"",
		"auto_sni":true,
		"allow_insecure":false,
	}`
	cfg, err := ParseConfigJSON([]byte(input))
	if err != nil {
		t.Fatal(err)
	}
	if cfg.Server != "173.214.164.104" || cfg.Ports != "1-65535" {
		t.Fatalf("unexpected server profile: %+v", cfg)
	}
	if cfg.EffectiveSNI() != cfg.Server {
		t.Fatalf("AutoSNI should resolve to server host, got %q", cfg.EffectiveSNI())
	}
}

func TestParseConfigJSONRejectsWrongOutboundAndUnknownFields(t *testing.T) {
	cases := []string{
		`{"type":"xxx-core-udp","server":"vpn.example.net","server_port":443,"token":"secret"}`,
		`{"server":"vpn.example.net","ports":"443","username":"u","password":"p","token":"unexpected"}`,
		`{"server":"vpn.example.net","ports":"443","username":"u","password":"p"} { }`,
	}
	for _, input := range cases {
		if _, err := ParseConfigJSON([]byte(input)); err == nil {
			t.Errorf("ParseConfigJSON(%s) expected error", input)
		}
	}
}

func TestParseConfigJSONDoesNotEchoCredentialsInValidationError(t *testing.T) {
	input := `{"server":"vpn.example.net","ports":"0","username":"private-user","password":"private-password"}`
	_, err := ParseConfigJSON([]byte(input))
	if err == nil {
		t.Fatal("expected invalid port error")
	}
	if strings.Contains(err.Error(), "private-user") || strings.Contains(err.Error(), "private-password") {
		t.Fatalf("error leaked credentials: %v", err)
	}
}

