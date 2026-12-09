package v1

import (
	"encoding/binary"
	"encoding/hex"
	"errors"
)

const (
	Magic      = "XCORE"
	HeaderSize = 32
	MaxPayload = 1200
)

var (
	ErrInvalidPacket = errors.New("invalid XXX-CORE packet")
	ErrPayloadTooBig = errors.New("payload too large")
)

type SessionID [16]byte

func ParseSessionID(value string) (SessionID, error) {
	var id SessionID
	data, err := hex.DecodeString(value)
	if err != nil || len(data) != len(id) {
		return id, ErrInvalidPacket
	}
	copy(id[:], data)
	return id, nil
}

type Packet struct {
	Type      MessageType
	SessionID SessionID
	Sequence  uint32
	Payload   []byte
}

func Encode(p Packet) ([]byte, error) {
	if len(p.Payload) > MaxPayload {
		return nil, ErrPayloadTooBig
	}
	if p.Type < MessageHello || p.Type > MessageClose {
		return nil, ErrInvalidPacket
	}
	buf := make([]byte, HeaderSize+len(p.Payload))
	copy(buf[0:5], Magic)
	buf[5] = byte(ProtocolVersion)
	buf[6] = byte(p.Type)
	copy(buf[8:24], p.SessionID[:])
	binary.BigEndian.PutUint32(buf[24:28], p.Sequence)
	binary.BigEndian.PutUint32(buf[28:32], uint32(len(p.Payload)))
	copy(buf[HeaderSize:], p.Payload)
	return buf, nil
}

func Decode(data []byte) (Packet, error) {
	var p Packet
	if len(data) < HeaderSize || string(data[0:5]) != Magic {
		return p, ErrInvalidPacket
	}
	if data[5] != byte(ProtocolVersion) || data[7] != 0 {
		return p, ErrInvalidPacket
	}
	p.Type = MessageType(data[6])
	if p.Type < MessageHello || p.Type > MessageClose {
		return p, ErrInvalidPacket
	}
	payloadLen := binary.BigEndian.Uint32(data[28:32])
	if payloadLen > MaxPayload || uint64(len(data)) != uint64(HeaderSize)+uint64(payloadLen) {
		return p, ErrInvalidPacket
	}
	copy(p.SessionID[:], data[8:24])
	p.Sequence = binary.BigEndian.Uint32(data[24:28])
	p.Payload = append([]byte(nil), data[HeaderSize:]...)
	return p, nil
}
