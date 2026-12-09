package v1

import (
	"encoding/binary"
	"errors"
)

var ErrInvalidIPPacket = errors.New("invalid IP packet")

func ValidateIPPacket(data []byte) error {
	if len(data) == 0 || len(data) > MaxPayload {
		return ErrInvalidIPPacket
	}
	switch data[0] >> 4 {
	case 4:
		if len(data) < 20 {
			return ErrInvalidIPPacket
		}
		headerLen := int(data[0]&0x0F) * 4
		if headerLen < 20 || headerLen > len(data) {
			return ErrInvalidIPPacket
		}
		totalLen := int(binary.BigEndian.Uint16(data[2:4]))
		if totalLen != len(data) || totalLen < headerLen {
			return ErrInvalidIPPacket
		}
	case 6:
		if len(data) < 40 {
			return ErrInvalidIPPacket
		}
		payloadLen := int(binary.BigEndian.Uint16(data[4:6]))
		if 40+payloadLen != len(data) {
			return ErrInvalidIPPacket
		}
	default:
		return ErrInvalidIPPacket
	}
	return nil
}

func EncodeIPPacket(sessionID SessionID, sequence uint32, data []byte) ([]byte, error) {
	if err := ValidateIPPacket(data); err != nil {
		return nil, err
	}
	return Encode(Packet{Type: MessageData, SessionID: sessionID, Sequence: sequence, Payload: data})
}

func DecodeIPPacket(data []byte) (Packet, error) {
	packet, err := Decode(data)
	if err != nil {
		return Packet{}, err
	}
	if packet.Type != MessageData {
		return Packet{}, ErrInvalidPacket
	}
	if err := ValidateIPPacket(packet.Payload); err != nil {
		return Packet{}, err
	}
	return packet, nil
}
