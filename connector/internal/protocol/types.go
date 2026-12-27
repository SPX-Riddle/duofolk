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
	TurnType   string `json:"turnType"`
	TurnID     string `json:"turnId"`
	ContextKey string `json:"contextKey"`
	// OwnerLanguage is the language for the connector's own sentences in the chat; empty means English.
	OwnerLanguage string `json:"ownerLanguage,omitempty"`
	Conversation  struct {
		ID   string `json:"id"`
		Kind string `json:"conversationType"`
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
	Event       *struct {
		Type     string     `json:"type"`
		Deadline *Timestamp `json:"deadline,omitempty"`
	} `json:"event,omitempty"`
	conversationPresent  bool
	triggerPresent       bool
	promptPresent        bool
	promptVersionPresent bool
	promptMessagePresent bool
	attachmentsPresent   bool
	historyPresent       bool
	legacyKindPresent    bool
	promptNullPresent    bool
}

// UnmarshalJSON remembers explicit empty chat-only fields so event validation
// cannot confuse an omitted field with an empty array or object on the wire.
func (t *Turn) UnmarshalJSON(data []byte) error {
	type turnAlias Turn
	var decoded turnAlias
	if err := json.Unmarshal(data, &decoded); err != nil {
		return err
	}
	var fields map[string]json.RawMessage
	if err := json.Unmarshal(data, &fields); err != nil {
		return err
	}
	*t = Turn(decoded)
	_, t.conversationPresent = fields["conversation"]
	_, t.triggerPresent = fields["trigger"]
	_, t.promptPresent = fields["prompt"]
	_, t.attachmentsPresent = fields["attachments"]
	if conversation, ok := fields["conversation"]; ok {
		var conversationFields map[string]json.RawMessage
		if err := json.Unmarshal(conversation, &conversationFields); err != nil {
			return err
		}
		_, t.legacyKindPresent = conversationFields["kind"]
	}
	if prompt, ok := fields["prompt"]; ok {
		var promptFields map[string]json.RawMessage
		if err := json.Unmarshal(prompt, &promptFields); err != nil {
			return err
		}
		for _, name := range []string{"version", "message", "messageWithHistory"} {
			// A JSON null decodes to "" without error, but the schema types these fields as strings.
			if raw, ok := promptFields[name]; ok && string(raw) == "null" {
				t.promptNullPresent = true
			}
		}
		_, t.promptVersionPresent = promptFields["version"]
		_, t.promptMessagePresent = promptFields["message"]
		_, t.historyPresent = promptFields["messageWithHistory"]
	}
	return nil
}

// Validate checks the identity fields of the turn.
func (t Turn) Validate() error {
	if t.TurnType != "chat" && t.TurnType != "event" {
		return Fail("INVALID_MESSAGE", "invalid turn type")
	}
	if t.legacyKindPresent {
		return Fail("INVALID_MESSAGE", "deprecated conversation kind field")
	}
	if !decimal.MatchString(t.TurnID) || t.ContextKey == "" || len(t.ContextKey) > 128 {
		return Fail("INVALID_MESSAGE", "invalid turn identity")
	}
	if t.TurnType == "chat" && !decimal.MatchString(t.Conversation.ID) {
		return Fail("INVALID_MESSAGE", "invalid chat turn identity")
	}
	if t.TurnType == "chat" && t.Conversation.Kind != "direct" &&
		t.Conversation.Kind != "group" && t.Conversation.Kind != "system" {
		return Fail("INVALID_MESSAGE", "invalid conversation type")
	}
	if t.TurnType == "chat" && (!t.conversationPresent || !t.triggerPresent || !t.promptPresent) {
		return Fail("INVALID_MESSAGE", "chat turn is missing required fields")
	}
	if t.promptNullPresent {
		return Fail("INVALID_MESSAGE", "prompt fields must be strings")
	}
	if t.TurnType == "chat" && (!t.promptVersionPresent || !t.promptMessagePresent) {
		return Fail("INVALID_MESSAGE", "chat prompt is missing required fields")
	}
	if t.TurnType == "chat" && (!decimal.MatchString(t.Trigger.MessageID) ||
		!decimal.MatchString(t.Trigger.ConversationSeq) || !decimal.MatchString(t.Trigger.SenderID) ||
		t.Trigger.SentAt.IsZero()) {
		return Fail("INVALID_MESSAGE", "invalid chat trigger")
	}
	if t.TurnType == "event" && (t.Event == nil || t.Event.Type == "" || t.Prompt.Message == "") {
		return Fail("INVALID_MESSAGE", "invalid event turn")
	}
	if t.TurnType == "event" && (t.conversationPresent || t.Conversation.ID != "" ||
		t.triggerPresent || t.Trigger.MessageID != "" || t.attachmentsPresent ||
		len(t.Attachments) > 0 || t.historyPresent || t.Prompt.MessageWithHistory != "") {
		return Fail("INVALID_MESSAGE", "event turn contains chat-only fields")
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
	TurnType            string `json:"turnType"`
	ConversationID      string `json:"conversationId,omitempty"`
	TurnID              string `json:"turnId"`
	conversationPresent bool
}

// UnmarshalJSON distinguishes an omitted event conversationId from explicit null or empty values.
func (l *Locator) UnmarshalJSON(data []byte) error {
	type locatorAlias Locator
	var decoded locatorAlias
	if err := json.Unmarshal(data, &decoded); err != nil {
		return err
	}
	var fields map[string]json.RawMessage
	if err := json.Unmarshal(data, &fields); err != nil {
		return err
	}
	*l = Locator(decoded)
	_, l.conversationPresent = fields["conversationId"]
	return nil
}

// Locator returns the identity of the turn.
func (t Turn) Locator() Locator {
	return Locator{TurnType: t.TurnType, ConversationID: t.Conversation.ID, TurnID: t.TurnID}
}

// Key returns a string that is unique per turn.
func (l Locator) Key() string { return l.TurnType + ":" + l.ConversationID + ":" + l.TurnID }

// Validate checks a wire locator, including its turn-type-specific identity.
func (l Locator) Validate() error {
	if (l.TurnType != "chat" && l.TurnType != "event") || !decimal.MatchString(l.TurnID) {
		return Fail("INVALID_MESSAGE", "invalid turn locator")
	}
	if l.TurnType == "chat" && !decimal.MatchString(l.ConversationID) {
		return Fail("INVALID_MESSAGE", "invalid chat turn locator")
	}
	if l.TurnType == "event" && (l.conversationPresent || l.ConversationID != "") {
		return Fail("INVALID_MESSAGE", "event locator has a conversation")
	}
	return nil
}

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
	Format        string   `json:"format,omitempty"`
	Text          string   `json:"text"`
	AttachmentIDs []string `json:"attachmentIds,omitempty"`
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

// UnmarshalJSON keeps the embedded locator from consuming the entire result payload.
func (r *Result) UnmarshalJSON(data []byte) error {
	var wire struct {
		TurnType       string    `json:"turnType"`
		ConversationID string    `json:"conversationId"`
		TurnID         string    `json:"turnId"`
		Outcome        string    `json:"outcome"`
		Reply          *Reply    `json:"reply"`
		Thinking       *Thinking `json:"thinking"`
		Runtime        *struct {
			Model string `json:"model"`
		} `json:"runtime"`
		Error      *Error    `json:"error"`
		FinishedAt Timestamp `json:"finishedAt"`
	}
	if err := json.Unmarshal(data, &wire); err != nil {
		return err
	}
	var fields map[string]json.RawMessage
	if err := json.Unmarshal(data, &fields); err != nil {
		return err
	}
	_, conversationPresent := fields["conversationId"]
	r.Locator = Locator{
		TurnType: wire.TurnType, ConversationID: wire.ConversationID, TurnID: wire.TurnID,
		conversationPresent: conversationPresent,
	}
	r.Outcome = wire.Outcome
	r.Reply = wire.Reply
	r.Thinking = wire.Thinking
	r.Runtime = wire.Runtime
	r.Error = wire.Error
	r.FinishedAt = wire.FinishedAt
	return nil
}

// MarshalJSON keeps chat and event reply shapes distinct. Chat consumers
// require an explicit empty attachment list, while event replies are text-only.
func (r Result) MarshalJSON() ([]byte, error) {
	var reply any
	if r.Reply != nil {
		if r.TurnType == "event" {
			reply = struct {
				Text string `json:"text"`
			}{Text: r.Reply.Text}
		} else {
			ids := r.Reply.AttachmentIDs
			if ids == nil {
				ids = []string{}
			}
			reply = struct {
				Format        string   `json:"format"`
				Text          string   `json:"text"`
				AttachmentIDs []string `json:"attachmentIds"`
			}{Format: r.Reply.Format, Text: r.Reply.Text, AttachmentIDs: ids}
		}
	}
	return json.Marshal(struct {
		Locator
		Outcome  string    `json:"outcome"`
		Reply    any       `json:"reply,omitempty"`
		Thinking *Thinking `json:"thinking,omitempty"`
		Runtime  *struct {
			Model string `json:"model"`
		} `json:"runtime,omitempty"`
		Error      *Error    `json:"error,omitempty"`
		FinishedAt Timestamp `json:"finishedAt"`
	}{
		Locator: r.Locator, Outcome: r.Outcome, Reply: reply, Thinking: r.Thinking,
		Runtime: r.Runtime, Error: r.Error, FinishedAt: r.FinishedAt,
	})
}

// RuntimeStatus reports the state of an Agent runtime.
type RuntimeStatus struct {
	Kind    string `json:"runtimeId"`
	Version string `json:"version"`
	Model   string `json:"model,omitempty"`
	RunMode string `json:"runMode"`
	State   string `json:"state"`
	Detail  string `json:"detail,omitempty"`
}

// UnmarshalJSON rejects the retired kind alias while allowing unknown future fields.
func (r *RuntimeStatus) UnmarshalJSON(data []byte) error {
	type runtimeStatusAlias RuntimeStatus
	var decoded runtimeStatusAlias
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
	*r = RuntimeStatus(decoded)
	return nil
}

// Welcome is the server answer to hello, with the limits for the connection.
type Welcome struct {
	Protocol       string `json:"protocol"`
	ConnectionID   string `json:"connectionId"`
	RunModeCeiling string `json:"runModeCeiling"`
	Limits         struct {
		TurnIdleTimeoutSeconds  int `json:"turnIdleTimeoutSeconds"`
		MaxAttachments          int `json:"maxAttachments"`
		MaxFullTextAttachments  int `json:"maxFullTextAttachments"`
		MaxFileBytes            int `json:"maxFileBytes"`
		MaxTotalAttachmentBytes int `json:"maxTotalAttachmentBytes"`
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
