package v1

import (
	"bytes"
	"testing"
)

func TestEncodeDecodeRoundTrip(t *testing.T) {
	id := SessionID{1, 2, 3, 4}
	want := Packet{Type: MessageData, SessionID: id, Sequence: 42, Payload: []byte("hello")}
	encoded, err := Encode(want)
	if err != nil {
		t.Fatal(err)
	}
	got, err := Decode(encoded)
	if err != nil {
		t.Fatal(err)
	}
	if got.Type != want.Type || got.SessionID != want.SessionID || got.Sequence != want.Sequence || !bytes.Equal(got.Payload, want.Payload) {
		t.Fatalf("round trip mismatch: %#v", got)
	}
}

func TestDecodeRejectsInvalidMagic(t *testing.T) {
	data := make([]byte, HeaderSize)
	if _, err := Decode(data); err == nil {
		t.Fatal("expected invalid packet error")
	}
}
