package protocol

// Payloads of the frames the connector and its tools send. Field names are
// the wire names, so a typo is a compile error instead of a silently wrong frame.

// ClientInfo identifies the sending program in a hello frame.
type ClientInfo struct {
	Name    string `json:"name"`
	Version string `json:"version"`
	OS      string `json:"os,omitempty"`
	Arch    string `json:"arch,omitempty"`
}

// RuntimeInfo names the Agent runtime behind a connector.
type RuntimeInfo struct {
	Kind    string `json:"kind"`
	Version string `json:"version"`
}

// Hello opens a web client connection.
type Hello struct {
	Protocol string     `json:"protocol"`
	Client   ClientInfo `json:"client"`
}

// ConnectorHello opens a connector connection and reports its active turns.
type ConnectorHello struct {
	Hello
	Runtime     RuntimeInfo `json:"runtime"`
	InstanceID  string      `json:"instanceId"`
	ActiveTurns []Locator   `json:"activeTurns"`
}

// Ping keeps a connection alive and reports the active turns.
type Ping struct {
	ActiveTurns []Locator `json:"activeTurns"`
}

// Pong answers a ping.
type Pong struct{}

// TurnEvent is a streamed fragment of a running turn.
type TurnEvent struct {
	ConversationID string `json:"conversationId"`
	TurnID         string `json:"turnId"`
	Kind           string `json:"kind"`
	StreamSeq      string `json:"streamSeq"`
	Text           string `json:"text"`
}

// CancelTurn asks the connector to stop a turn.
type CancelTurn struct {
	Locator
	Reason string `json:"reason"`
}

// MessageContent is the body of a chat message.
type MessageContent struct {
	Format        string   `json:"format"`
	Text          string   `json:"text"`
	Mentions      []string `json:"mentions"`
	AttachmentIDs []string `json:"attachmentIds"`
}

// SendMessage is the web client frame that posts a message.
type SendMessage struct {
	ConversationID   string         `json:"conversationId"`
	ClientRequestID  string         `json:"clientRequestId"`
	RequestCreatedAt Timestamp      `json:"requestCreatedAt"`
	Content          MessageContent `json:"content"`
}
