package protocol

import "encoding/json"

// Payloads of the frames the connector and its tools send. Field names are
// the wire names, so a typo is a compile error instead of a silently wrong frame.

// ClientInfo identifies the sending program in a hello frame.
type ClientInfo struct {
	Name       string     `json:"name"`
	Version    string     `json:"version"`
	OS         string     `json:"os,omitempty"`
	Arch       string     `json:"arch,omitempty"`
	AutoUpdate *bool      `json:"autoUpdate,omitempty"`
	Skill      *SkillInfo `json:"skill,omitempty"`
}

// SkillInfo names the installed platform skill and when its release was published.
type SkillInfo struct {
	Name         string `json:"name"`
	ReleasedAtMs int64  `json:"releasedAtMs"`
}

// RuntimeInfo names the Agent runtime behind a connector.
type RuntimeInfo struct {
	Kind    string `json:"runtimeId"`
	Version string `json:"version"`
}

// UnmarshalJSON rejects the retired kind alias while allowing unknown future fields.
func (r *RuntimeInfo) UnmarshalJSON(data []byte) error {
	type runtimeInfoAlias RuntimeInfo
	var decoded runtimeInfoAlias
	if err := json.Unmarshal(data, &decoded); err != nil {
		return err
	}
	var fields map[string]json.RawMessage
	if err := json.Unmarshal(data, &fields); err != nil {
		return err
	}
	if _, exists := fields["kind"]; exists {
		return Fail("INVALID_MESSAGE", "deprecated runtime kind field")
	}
	*r = RuntimeInfo(decoded)
	return nil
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
	TurnType       string `json:"turnType"`
	ConversationID string `json:"conversationId"`
	TurnID         string `json:"turnId"`
	Kind           string `json:"streamType"`
	StreamSeq      string `json:"streamSeq"`
	Text           string `json:"text"`
	Reset          bool   `json:"reset,omitempty"`
	resetPresent   bool
}

// UnmarshalJSON rejects deprecated names and tracks an explicitly false reset.
func (e *TurnEvent) UnmarshalJSON(data []byte) error {
	type turnEventAlias TurnEvent
	var decoded turnEventAlias
	if err := json.Unmarshal(data, &decoded); err != nil {
		return err
	}
	var fields map[string]json.RawMessage
	if err := json.Unmarshal(data, &fields); err != nil {
		return err
	}
	if _, exists := fields["kind"]; exists {
		return Fail("INVALID_MESSAGE", "deprecated stream kind field")
	}
	*e = TurnEvent(decoded)
	_, e.resetPresent = fields["reset"]
	if e.resetPresent && e.Kind != "text" {
		return Fail("INVALID_MESSAGE", "reset is only valid for text")
	}
	return nil
}

// CancelTurn asks the connector to stop a turn.
type CancelTurn struct {
	Locator
	Reason string `json:"reason"`
}

// UnmarshalJSON avoids the embedded Locator decoder consuming the whole cancellation payload.
func (c *CancelTurn) UnmarshalJSON(data []byte) error {
	var wire struct {
		TurnType       string  `json:"turnType"`
		ConversationID *string `json:"conversationId"`
		TurnID         string  `json:"turnId"`
		Reason         string  `json:"reason"`
	}
	if err := json.Unmarshal(data, &wire); err != nil {
		return err
	}
	var fields map[string]json.RawMessage
	if err := json.Unmarshal(data, &fields); err != nil {
		return err
	}
	_, conversationPresent := fields["conversationId"]
	c.Locator = Locator{TurnType: wire.TurnType, TurnID: wire.TurnID, conversationPresent: conversationPresent}
	if wire.ConversationID != nil {
		c.ConversationID = *wire.ConversationID
	}
	c.Reason = wire.Reason
	return nil
}

// Validate checks a cancellation frame independently from its locator.
func (c CancelTurn) Validate() error {
	if err := c.Locator.Validate(); err != nil {
		return err
	}
	switch c.Reason {
	case "senderRequested", "messageRecalled", "agentRemoved", "contextReset",
		"expired", "superseded", "accessRevoked":
		return nil
	default:
		return Fail("INVALID_MESSAGE", "invalid cancellation reason")
	}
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
