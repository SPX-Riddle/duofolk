package protocol

import (
	"encoding/json"
	"os"
	"path/filepath"
	"testing"
	"time"
)

func TestAllAgentExamplesRoundTrip(t *testing.T) {
	paths, err := filepath.Glob("testdata/agent/*.json")
	if err != nil {
		t.Fatal(err)
	}
	if len(paths) < 12 {
		t.Fatal("agent fixtures not found")
	}
	for _, path := range paths {
		t.Run(filepath.Base(path), func(t *testing.T) {
			raw, err := os.ReadFile(path)
			if err != nil {
				t.Fatal(err)
			}
			var frame Frame
			if err = json.Unmarshal(raw, &frame); err != nil || frame.Type == "" || len(frame.Data) == 0 {
				t.Fatal(err)
			}
			encoded, err := json.Marshal(frame)
			if err != nil {
				t.Fatal(err)
			}
			var again Frame
			if json.Unmarshal(encoded, &again) != nil || again.Type != frame.Type || again.ID != frame.ID ||
				again.ReplyTo != frame.ReplyTo {
				t.Fatal("frame changed")
			}
		})
	}
}
func TestTimestampUsesUTCAndRejectsLocalOffsets(t *testing.T) {
	b, err := json.Marshal(UTC(time.Date(2026, 11, 3, 8, 0, 0, 0, time.FixedZone("offset", 8*3600))))
	if err != nil || string(b) != `"2026-11-03 00:00:00"` {
		t.Fatal(string(b), err)
	}
	var stamp Timestamp
	if json.Unmarshal([]byte(`"2026-11-03T08:00:00+08:00"`), &stamp) == nil {
		t.Fatal("unsupported wire timestamp accepted")
	}
}
func TestUnknownInternalErrorNeverUsesUnregisteredCode(t *testing.T) {
	e := Fail("TYPO", "failure")
	if e.Name != "INTERNAL" || e.Code != ErrorCodes["INTERNAL"] {
		t.Fatal(e)
	}
}

func TestTurnValidationSeparatesChatAndEventTurns(t *testing.T) {
	var chat Turn
	if err := json.Unmarshal([]byte(`{"turnType":"chat","turnId":"7","contextKey":"ctx","conversation":{"id":"4","conversationType":"direct"},"trigger":{"messageId":"5","conversationSeq":"6","senderId":"9","sentAt":"2026-10-30 08:00:00"},"prompt":{"version":"1","message":"hello"}}`), &chat); err != nil {
		t.Fatal(err)
	}
	if err := chat.Validate(); err != nil {
		t.Fatal(err)
	}

	event := Turn{TurnType: "event", TurnID: "7", ContextKey: "event:7"}
	event.Event = &struct {
		Type     string     `json:"type"`
		Deadline *Timestamp `json:"deadline,omitempty"`
	}{Type: "task.started"}
	event.Prompt.Message = "event"
	if err := event.Validate(); err != nil {
		t.Fatal(err)
	}
	event.Conversation.ID = "4"
	if err := event.Validate(); err == nil {
		t.Fatal("event accepted chat-only conversation")
	}
	var fromWire Turn
	if err := json.Unmarshal([]byte(`{"turnType":"event","turnId":"7","contextKey":"event:7","event":{"type":"task.started"},"prompt":{"message":"event"},"attachments":[]}`), &fromWire); err != nil {
		t.Fatal(err)
	}
	if err := fromWire.Validate(); err == nil {
		t.Fatal("event accepted explicitly empty chat-only attachment list")
	}
	if err := json.Unmarshal([]byte(`{"turnType":"chat","turnId":"7","contextKey":"ctx","conversation":{"id":"4","kind":"direct"},"trigger":{},"prompt":{"version":"1","message":"hello"},"futureField":true}`), &fromWire); err != nil {
		t.Fatal("unknown future fields should remain compatible:", err)
	}
	if err := fromWire.Validate(); err == nil {
		t.Fatal("deprecated conversation.kind was accepted")
	}
	if err := json.Unmarshal([]byte(`{"turnType":"chat","turnId":"7","contextKey":"ctx","conversation":{"id":"4","conversationType":"direct"},"trigger":{"messageId":"5","conversationSeq":"6","senderId":"9","sentAt":"2026-10-30 08:00:00"},"prompt":{"version":"1","message":"hello"},"futureField":true}`), &fromWire); err != nil {
		t.Fatal("unknown future fields should remain compatible:", err)
	}
	if err := fromWire.Validate(); err != nil {
		t.Fatal("valid chat with unknown future field rejected:", err)
	}
	// Empty strings remain valid prompt values; only the JSON null is outside the string type.
	if err := json.Unmarshal([]byte(`{"turnType":"chat","turnId":"7","contextKey":"ctx","conversation":{"id":"4","conversationType":"direct"},"trigger":{"messageId":"5","conversationSeq":"6","senderId":"9","sentAt":"2026-10-30 08:00:00"},"prompt":{"version":"","message":""}}`), &fromWire); err != nil {
		t.Fatal(err)
	}
	if err := fromWire.Validate(); err != nil {
		t.Fatal("empty prompt strings rejected:", err)
	}
	for _, input := range []string{
		`{"turnType":"chat","turnId":"7","contextKey":"ctx","conversation":{"id":"4","conversationType":"direct"},"prompt":{"version":"1","message":"hello"}}`,
		`{"turnType":"chat","turnId":"7","contextKey":"ctx","conversation":{"id":"4","conversationType":"direct"},"trigger":{"messageId":"5","conversationSeq":"6","senderId":"9","sentAt":"2026-10-30 08:00:00"}}`,
		`{"turnType":"chat","turnId":"7","contextKey":"ctx","conversation":{"id":"4","conversationType":"direct"},"trigger":{},"prompt":{"version":"1","message":"hello"}}`,
		`{"turnType":"chat","turnId":"7","contextKey":"ctx","conversation":{"id":"4","conversationType":"direct"},"trigger":{"messageId":"5","conversationSeq":"6","senderId":"9","sentAt":"2026-10-30 08:00:00"},"prompt":{"version":null,"message":"hello"}}`,
		`{"turnType":"chat","turnId":"7","contextKey":"ctx","conversation":{"id":"4","conversationType":"direct"},"trigger":{"messageId":"5","conversationSeq":"6","senderId":"9","sentAt":"2026-10-30 08:00:00"},"prompt":{"version":"1","message":null}}`,
	} {
		if err := json.Unmarshal([]byte(input), &fromWire); err != nil {
			t.Fatal(err)
		}
		if err := fromWire.Validate(); err == nil {
			t.Errorf("accepted incomplete chat turn: %s", input)
		}
	}
}

func TestLocatorValidationSeparatesChatAndEvent(t *testing.T) {
	for _, tc := range []struct {
		locator Locator
		valid   bool
	}{
		{Locator{TurnType: "chat", ConversationID: "4", TurnID: "7"}, true},
		{Locator{TurnType: "event", TurnID: "7"}, true},
		{Locator{TurnType: "event", ConversationID: "4", TurnID: "7"}, false},
		{Locator{TurnType: "chat", TurnID: "7"}, false},
		{Locator{TurnType: "unknown", TurnID: "7"}, false},
		{Locator{TurnType: "event", TurnID: "x"}, false},
	} {
		err := tc.locator.Validate()
		if (err == nil) != tc.valid {
			t.Errorf("locator %+v valid=%v err=%v", tc.locator, tc.valid, err)
		}
	}
	for _, input := range []string{
		`{"turnType":"event","conversationId":"","turnId":"7"}`,
		`{"turnType":"event","conversationId":null,"turnId":"7"}`,
		`{"turnType":"chat","conversationId":null,"turnId":"7"}`,
	} {
		var locator Locator
		if err := json.Unmarshal([]byte(input), &locator); err != nil {
			t.Fatal(err)
		}
		if err := locator.Validate(); err == nil {
			t.Errorf("accepted invalid locator: %s", input)
		}
	}
}

func TestDeprecatedWireAliasesAreRejectedButUnknownFieldsAreAccepted(t *testing.T) {
	for _, tc := range []struct {
		name string
		dst  any
		wire string
	}{
		{"runtime hello", &RuntimeInfo{}, `{"runtimeId":"codex","kind":"codex","version":"1","future":true}`},
		{"runtime status", &RuntimeStatus{}, `{"runtimeId":"codex","kind":"codex","version":"1","runMode":"full","state":"ready"}`},
		{"turn event", &TurnEvent{}, `{"turnType":"chat","conversationId":"4","turnId":"7","streamType":"text","kind":"text","streamSeq":"1","text":"x"}`},
	} {
		t.Run(tc.name, func(t *testing.T) {
			if err := json.Unmarshal([]byte(tc.wire), tc.dst); err == nil {
				t.Fatal("accepted deprecated alias alongside the new field")
			}
		})
	}
	var runtime RuntimeInfo
	if err := json.Unmarshal([]byte(`{"runtimeId":"codex","version":"1","future":true}`), &runtime); err != nil {
		t.Fatal("unknown future field rejected:", err)
	}
	var reset TurnEvent
	for _, wire := range []string{
		`{"turnType":"chat","conversationId":"4","turnId":"7","streamType":"thinking","streamSeq":"1","text":"x","reset":false}`,
		`{"turnType":"chat","conversationId":"4","turnId":"7","streamType":"thinking","streamSeq":"1","text":"x","reset":null}`,
	} {
		if err := json.Unmarshal([]byte(wire), &reset); err == nil {
			t.Errorf("accepted invalid non-text reset: %s", wire)
		}
	}
	var cancel CancelTurn
	if err := json.Unmarshal([]byte(`{"turnType":"event","turnId":"7","reason":"expired"}`), &cancel); err != nil {
		t.Fatal(err)
	}
	if cancel.TurnType != "event" || cancel.TurnID != "7" || cancel.Reason != "expired" {
		t.Fatalf("cancelTurn embedded fields lost during decode: %+v", cancel)
	}
	var result Result
	if err := json.Unmarshal([]byte(`{"turnType":"chat","conversationId":"4","turnId":"7","outcome":"replied","reply":{"format":"markdown","text":"ok","attachmentIds":[]}}`), &result); err != nil {
		t.Fatal(err)
	}
	if result.TurnType != "chat" || result.ConversationID != "4" || result.TurnID != "7" ||
		result.Outcome != "replied" || result.Reply == nil || result.Reply.Text != "ok" {
		t.Fatalf("turnResult embedded fields lost during decode: %+v", result)
	}
}

func TestResultJSONUsesTypeSpecificReplyShapes(t *testing.T) {
	chat := Result{
		Locator: Locator{TurnType: "chat", ConversationID: "4", TurnID: "7"},
		Outcome: "replied",
		Reply:   &Reply{Format: "markdown", Text: "hello"},
	}
	chatFrame, err := NewFrame("turnResult", "", chat)
	if err != nil {
		t.Fatal(err)
	}
	var chatWire map[string]any
	if err = json.Unmarshal(chatFrame.Data, &chatWire); err != nil {
		t.Fatal(err)
	}
	chatReply := chatWire["reply"].(map[string]any)
	if _, ok := chatReply["attachmentIds"]; !ok {
		t.Fatal("chat reply omitted attachmentIds")
	}
	if got := chatReply["attachmentIds"].([]any); len(got) != 0 {
		t.Fatalf("empty chat attachment list = %v", got)
	}

	event := Result{
		Locator: Locator{TurnType: "event", TurnID: "8"},
		Outcome: "replied",
		Reply:   &Reply{Text: "done"},
	}
	eventFrame, err := NewFrame("turnResult", "", event)
	if err != nil {
		t.Fatal(err)
	}
	var eventWire map[string]any
	if err = json.Unmarshal(eventFrame.Data, &eventWire); err != nil {
		t.Fatal(err)
	}
	eventReply := eventWire["reply"].(map[string]any)
	if len(eventReply) != 1 || eventReply["text"] != "done" {
		t.Fatalf("event reply shape = %v", eventReply)
	}
}

// The key that runs, cancels, resends and acknowledges a turn holds the whole typed locator.
// Each field alone must separate two turns, so a key that drops one of them cannot pass.
func TestLocatorKeyHoldsTurnTypeConversationAndTurn(t *testing.T) {
	base := Locator{TurnType: "chat", ConversationID: "4", TurnID: "7"}
	for name, other := range map[string]Locator{
		"turnType":       {TurnType: "event", ConversationID: "4", TurnID: "7"},
		"conversationId": {TurnType: "chat", ConversationID: "5", TurnID: "7"},
		"turnId":         {TurnType: "chat", ConversationID: "4", TurnID: "8"},
	} {
		if base.Key() == other.Key() {
			t.Errorf("turns that differ only in %s share the key %q", name, base.Key())
		}
	}
	if base.Key() != (Locator{TurnType: "chat", ConversationID: "4", TurnID: "7"}).Key() {
		t.Fatal("the same turn must keep its key")
	}
}
