package protocol

import (
	"encoding/json"
	"fmt"
	"regexp"
	"time"
)

// TimeFormat is the wire format of every timestamp (UTC).
const TimeFormat = "2006-01-02 15:04:05"

// MaxFrameBytes is the largest frame either side accepts.
const MaxFrameBytes = 1 << 20

// MaxFileBytes is the largest attachment file.
const MaxFileBytes = 20 << 20

// MaxTextCodePoints is the longest message or reply text, counted in code points.
const MaxTextCodePoints = 16000

var decimal = regexp.MustCompile(`^[1-9][0-9]*$`)

// Frame is the envelope of every message on the connection.
type Frame struct {
	Type    string          `json:"type"`
	ID      string          `json:"id,omitempty"`
	ReplyTo string          `json:"replyTo,omitempty"`
	Data    json.RawMessage `json:"data"`
}

// NewFrame serializes data into a frame of the given type.
func NewFrame(kind, id string, data any) (Frame, error) {
	b, err := json.Marshal(data)
	if err != nil {
		return Frame{}, fmt.Errorf("encode %s frame: %w", kind, err)
	}
	return Frame{Type: kind, ID: id, Data: b}, nil
}

// Sender is the sending side of a connection.
type Sender interface {
	Send(Frame) error
}

// Send builds a frame and sends it on s.
func Send(s Sender, kind, id string, data any) error {
	frame, err := NewFrame(kind, id, data)
	if err != nil {
		return err
	}
	return s.Send(frame)
}

// Decode reads the data of frame as T.
func Decode[T any](frame Frame) (T, error) {
	var value T
	err := json.Unmarshal(frame.Data, &value)
	return value, err
}

// Timestamp is a time that marshals in TimeFormat.
type Timestamp struct{ time.Time }

// UTC converts t to a Timestamp.
func UTC(t time.Time) Timestamp { return Timestamp{t.UTC()} }

// MarshalJSON writes the timestamp in TimeFormat.
func (t Timestamp) MarshalJSON() ([]byte, error) { return json.Marshal(t.UTC().Format(TimeFormat)) }

// UnmarshalJSON reads a timestamp in TimeFormat.
func (t *Timestamp) UnmarshalJSON(b []byte) error {
	var s string
	if err := json.Unmarshal(b, &s); err != nil {
		return err
	}
	v, err := time.Parse(TimeFormat, s)
	t.Time = v
	return err
}

// Turn is a unit of work the server hands to an Agent.
type Turn struct {
	TurnID     string `json:"turnId"`
	ContextKey string `json:"contextKey"`
	// OwnerLanguage is the language for the connector's own sentences in the chat; empty means English.
	OwnerLanguage string `json:"ownerLanguage,omitempty"`
	Conversation  struct {
		ID   string `json:"id"`
		Kind string `json:"kind"`
	} `json:"conversation"`
	Trigger struct {
		MessageID       string    `json:"messageId"`
		ConversationSeq string    `json:"conversationSeq"`
		SenderID        string    `json:"senderId"`
		SentAt          Timestamp `json:"sentAt"`
	} `json:"trigger"`
	Prompt struct {
		Version string `json:"version"`
		Message string `json:"message"`
		// MessageWithHistory, sent only for some direct turns, replaces Message as the first
		// input of a newly created native session.
		MessageWithHistory string `json:"messageWithHistory,omitempty"`
	} `json:"prompt"`
	Attachments []Attachment `json:"attachments,omitempty"`
}

// Validate checks the identity fields of the turn.
func (t Turn) Validate() error {
	if !decimal.MatchString(t.TurnID) || !decimal.MatchString(t.Conversation.ID) || t.ContextKey == "" || len(t.ContextKey) > 128 {
		return Fail("INVALID_MESSAGE", "invalid turn identity")
	}
	return nil
}

// Attachment is a file the sender attached to a turn.
type Attachment struct {
	ID        string    `json:"id"`
	Name      string    `json:"name"`
	MIME      string    `json:"mimeType"`
	Size      int64     `json:"size"`
	URL       string    `json:"url"`
	ExpiresAt Timestamp `json:"expiresAt"`
	SHA256    string    `json:"sha256"`
	Purpose   string    `json:"purpose,omitempty"`
}

// Locator identifies a turn within its conversation.
type Locator struct {
	ConversationID string `json:"conversationId"`
	TurnID         string `json:"turnId"`
}

// Locator returns the identity of the turn.
func (t Turn) Locator() Locator { return Locator{t.Conversation.ID, t.TurnID} }

// Key returns a string that is unique per turn.
func (l Locator) Key() string { return l.ConversationID + ":" + l.TurnID }

// Error is a protocol error with its numeric code.
type Error struct {
	Code    int    `json:"code"`
	Message string `json:"message"`
	Name    string `json:"-"`
}

func (e *Error) Error() string { return fmt.Sprintf("error %d %s: %s", e.Code, e.Name, e.Message) }

// Fail keeps message verbatim within the reply text limit, because the server
// publishes a failed turn's message as the Agent's reply.
func Fail(name, message string) *Error {
	if message == "" {
		message = name
	}
	if text := []rune(message); len(text) > MaxTextCodePoints {
		message = string(text[:MaxTextCodePoints])
	}
	code, ok := ErrorCodes[name]
	if !ok {
		code = ErrorCodes["INTERNAL"]
		name = "INTERNAL"
	}
	return &Error{Code: code, Name: name, Message: message}
}

// Reply is the Agent reply text and attachments.
type Reply struct {
	Format        string   `json:"format"`
	Text          string   `json:"text"`
	AttachmentIDs []string `json:"attachmentIds"`
}

// Thinking is the retained part of the Agent reasoning output.
type Thinking struct {
	Text          string `json:"text"`
	Truncated     bool   `json:"truncated"`
	OriginalBytes int64  `json:"originalBytes"`
}

// Result reports how a turn ended.
type Result struct {
	Locator
	Outcome  string    `json:"outcome"`
	Reply    *Reply    `json:"reply,omitempty"`
	Thinking *Thinking `json:"thinking,omitempty"`
	Runtime  *struct {
		Model string `json:"model"`
	} `json:"runtime,omitempty"`
	Error      *Error    `json:"error,omitempty"`
	FinishedAt Timestamp `json:"finishedAt"`
}

// RuntimeStatus reports the state of an Agent runtime.
type RuntimeStatus struct {
	Kind    string `json:"kind"`
	Version string `json:"version"`
	Model   string `json:"model,omitempty"`
	RunMode string `json:"runMode"`
	State   string `json:"state"`
	Detail  string `json:"detail,omitempty"`
}

// Welcome is the server answer to hello, with the limits for the connection.
type Welcome struct {
	Protocol       string `json:"protocol"`
	ConnectionID   string `json:"connectionId"`
	RunModeCeiling string `json:"runModeCeiling"`
	Limits         struct {
		TurnIdleTimeoutSeconds int `json:"turnIdleTimeoutSeconds"`
	} `json:"limits"`
	Connector struct {
		MinVersion    string `json:"minVersion"`
		LatestVersion string `json:"latestVersion"`
	} `json:"connector"`
	Time struct {
		DisplayTimeZone string    `json:"displayTimeZone"`
		ServerTime      Timestamp `json:"serverTime"`
	} `json:"time"`
}
