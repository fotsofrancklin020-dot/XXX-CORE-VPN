package v1

import (
	"encoding/binary"
	"testing"
)

func TestIPv4PacketValidationAndFraming(t *testing.T) {
	packet := make([]byte, 20)
	packet[0] = 0x45
	binary.BigEndian.PutUint16(packet[2:4], uint16(len(packet)))
	id := SessionID{9, 8, 7}
	encoded, err := EncodeIPPacket(id, 17, packet)
	if err != nil {
		t.Fatal(err)
	}
	decoded, err := DecodeIPPacket(encoded)
	if err != nil {
		t.Fatal(err)
	}
	if decoded.SessionID != id || decoded.Sequence != 17 || len(decoded.Payload) != 20 {
		t.Fatalf("unexpected decoded packet: %#v", decoded)
	}
}
