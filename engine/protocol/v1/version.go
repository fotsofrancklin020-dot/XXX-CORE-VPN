package v1

const (
	ProtocolName    = "XXX-CORE UDP"
	ProtocolVersion = 1
	ProtocolID      = "XCORE-UDP"
)

type MessageType uint8

const (
	MessageHello MessageType = iota + 1
	MessageAuth
	MessageConfig
	MessageKeepalive
	MessageData
	MessageClose
)
