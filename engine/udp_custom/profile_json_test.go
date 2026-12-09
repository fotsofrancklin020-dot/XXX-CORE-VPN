package udpcustom

import "testing"

func TestParseProfileJSON(t *testing.T) {
	input := `{
		"config":[{
			"name":"sample",
			"protocol":"UDP Custom",
			"host":"vpn.example.net",
			"port":1,
			"username":"sample-user",
			"password":"sample-password",
			"mode":"0",
			"serverAddress":"vpn.example.net:1-65535",
			"serverPort":"1-65535",
			"serverPortExplicit":true,
			"sni":"",
			"insecure":true,
			"autoSni":false,
			"rxReceive":50,
			"txTransfer":10,
			"recvWindow":2,
			"udpIdleTimeoutSeconds":30,
			"disableMtuDiscovery":false,
			"timeout":10,
			"max_reconnect":0
		}],
		"protections":{
			"accessMode":"lock_all",
			"expiryEnabled":true,
			"expiryTime":1798693200000,
			"hwidLockEnabled":false,
			"hwids":[],
			"loginHwidEnabled":false,
			"mobileDataOnly":true,
			"blockRoot":false,
			"providerLockEnabled":true,
			"providerCodes":["62403"],
			"note":"",
			"noteEnabled":true,
			"loginHwidAuthorizationRequired":false
		}
	}`
	profile, err := ParseProfileJSON([]byte(input))
	if err != nil {
		t.Fatal(err)
	}
	if profile.Config.Server != "vpn.example.net" || profile.Config.Ports != "1-65535" {
		t.Fatalf("unexpected server config: %+v", profile.Config)
	}
	if profile.Config.Mode != "0" || profile.Config.RXReceive != 50 || profile.Config.TXTransfer != 10 {
		t.Fatalf("transport tuning fields were not preserved: %+v", profile.Config)
	}
	if !profile.Config.AllowInsecure || profile.Config.AutoSNI {
		t.Fatalf("TLS flags were not preserved: %+v", profile.Config)
	}
	if profile.Protections.AccessMode != "lock_all" || !profile.Protections.MobileDataOnly ||
		!profile.Protections.ProviderLockEnabled || len(profile.Protections.ProviderCodes) != 1 {
		t.Fatalf("protection settings were not preserved: %+v", profile.Protections)
	}
}

func TestParseProfileJSONRejectsWrongProtocolAndPrimaryPort(t *testing.T) {
	base := `{"config":[{"name":"x","protocol":"UDP Custom","host":"vpn.example.net","port":1,"username":"u","password":"p","mode":"0","serverAddress":"vpn.example.net:10-20","serverPort":"10-20","serverPortExplicit":true,"sni":"","insecure":true,"autoSni":false,"rxReceive":50,"txTransfer":10,"recvWindow":2,"udpIdleTimeoutSeconds":30,"disableMtuDiscovery":false,"timeout":10,"max_reconnect":0}],"protections":{}}`
	if _, err := ParseProfileJSON([]byte(base)); err == nil {
		t.Fatal("expected primary port outside range to be rejected")
	}
	wrong := `{"config":[{"name":"x","protocol":"VMess","host":"vpn.example.net","port":443,"username":"u","password":"p","serverPort":"443"}],"protections":{}}`
	if _, err := ParseProfileJSON([]byte(wrong)); err == nil {
		t.Fatal("expected non-UDP-Custom protocol to be rejected")
	}
}

func TestParseProfileJSONRejectsMultipleEntriesAndUnknownFields(t *testing.T) {
	if _, err := ParseProfileJSON([]byte(`{"config":[{},{}],"protections":{}}`)); err == nil {
		t.Fatal("expected multiple entries to be rejected")
	}
	if _, err := ParseProfileJSON([]byte(`{"config":[{"protocol":"UDP Custom","unexpected":true}],"protections":{}}`)); err == nil {
		t.Fatal("expected unknown fields to be rejected")
	}
}
