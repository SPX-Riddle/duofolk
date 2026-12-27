package engine

import (
	"context"
	"strings"
	"testing"
	"time"

	"github.com/SPX-Riddle/duofolk/connector/internal/driver"
	"github.com/SPX-Riddle/duofolk/connector/internal/protocol"
	"github.com/SPX-Riddle/duofolk/connector/internal/result"
)

func eventTurn(id string) protocol.Frame {
	frame := protocol.Frame{Type: "turn", Data: []byte(`{"turnType":"event","turnId":"` + id +
		`","contextKey":"event-context","event":{"type":"task.started"},"prompt":{"message":"event ` + id + `"}}`)}
	decoded, err := protocol.Decode[protocol.Turn](frame)
	if err != nil {
		panic(err)
	}
	if err = decoded.Validate(); err != nil {
		panic(err)
	}
	return frame
}

func eventLocator(id string) protocol.Locator { return protocol.Locator{TurnType: "event", TurnID: id} }

func resultOf(t *testing.T, tr *memoryTransport, l protocol.Locator) *protocol.Result {
	t.Helper()
	for _, r := range tr.results() {
		if r.TurnType == l.TurnType && r.ConversationID == l.ConversationID && r.TurnID == l.TurnID {
			return &r
		}
	}
	return nil
}

// A chat turn and an event turn with the same number run side by side, in their own contexts,
// and stopping one leaves the other running.
func TestChatAndEventTurnsWithTheSameIDAreIndependent(t *testing.T) {
	d := newDriver(nil)
	e, tr := newEngine(t, d, Options{})
	if err := e.Receive(turn("7001", "4201")); err != nil {
		t.Fatal(err)
	}
	if err := e.Receive(eventTurn("7001")); err != nil {
		t.Fatal(err)
	}
	keys := map[string]bool{started(t, d): true, started(t, d): true}
	if !keys["ctx-4201"] || !keys["event-context"] {
		t.Fatal("each turn must run in its own context", keys)
	}
	if got := e.ActiveTurns(); len(got) != 2 {
		t.Fatal("both turns are active", got)
	}
	acks := tr.of("ack")
	if len(acks) != 2 {
		t.Fatal(len(acks))
	}
	ack, _ := protocol.Decode[map[string]any](acks[1])
	if ack["turnType"] != "event" || ack["conversationId"] != nil {
		t.Fatal("the event ack carries its type and no conversation", ack)
	}
	_ = e.Receive(mustFrame("cancelTurn", "", map[string]string{"turnType": "event", "turnId": "7001", "reason": "expired"}))
	waitFor(t, "cancelled event", func() bool { return resultOf(t, tr, eventLocator("7001")) != nil })
	if r := resultOf(t, tr, eventLocator("7001")); r.Outcome != "cancelled" {
		t.Fatal(r)
	}
	if resultOf(t, tr, locator("4201", "7001")) != nil {
		t.Fatal("cancelling the event stopped the chat turn")
	}
	close(d.release)
	waitFor(t, "chat result", func() bool { return resultOf(t, tr, locator("4201", "7001")) != nil })
	if r := resultOf(t, tr, locator("4201", "7001")); r.Outcome != "replied" || r.Reply.Text != "hello 7001" {
		t.Fatal(r)
	}
	// Each result is acknowledged by its own typed locator.
	_ = e.Receive(mustFrame("resultAck", "", eventLocator("7001")))
	if got := e.ActiveTurns(); len(got) != 1 || got[0] != locator("4201", "7001") {
		t.Fatal("the event ack settled the chat result", got)
	}
}

// An event turn streams nothing and keeps no thinking. A repeated delivery resends its result,
// so a result whose acknowledgement was lost is acknowledged again.
func TestEventTurnRepliesWithTextOnlyAndResendsItsResult(t *testing.T) {
	d := newDriver(func(_ context.Context, events chan<- driver.Event, _ <-chan struct{}) (driver.Outcome, error) {
		events <- driver.Event{Kind: driver.Reasoning, Text: "private"}
		events <- driver.Event{Kind: driver.Text, Text: "Ready\n"}
		events <- driver.Event{Kind: driver.Tool, Phase: driver.ToolStart}
		return driver.Outcome{Text: "  Ready\nATTACH: /tmp/file\n", Model: "m"}, nil
	})
	e, tr := newEngine(t, d, Options{})
	_ = e.Receive(eventTurn("8"))
	waitFor(t, "event result", func() bool { return len(tr.results()) == 1 })
	if n := len(tr.of("turnEvent")); n != 0 {
		t.Fatal("an event turn streamed", n)
	}
	frame := tr.of("turnResult")[0]
	raw := string(frame.Data)
	if strings.Contains(raw, "thinking") || strings.Contains(raw, "conversationId") || strings.Contains(raw, "attachmentIds") {
		t.Fatal(raw)
	}
	r := tr.results()[0]
	if r.Outcome != "replied" || r.Reply.Text != "Ready\nATTACH: /tmp/file" {
		t.Fatal(r)
	}
	_ = e.Receive(eventTurn("8"))
	if len(tr.results()) != 2 || string(tr.of("turnResult")[1].Data) != raw {
		t.Fatal("a repeated event turn must resend the same result")
	}
	_ = e.Receive(mustFrame("resultAck", "", eventLocator("8")))
	if len(e.ActiveTurns()) != 0 {
		t.Fatal("the result was not acknowledged")
	}
}

func TestEmptyOrSilentEventOutputIsNoReply(t *testing.T) {
	for _, text := range []string{"", "  \n", "done\nNO_REPLY"} {
		d := newDriver(func(context.Context, chan<- driver.Event, <-chan struct{}) (driver.Outcome, error) {
			return driver.Outcome{Text: text}, nil
		})
		e, tr := newEngine(t, d, Options{})
		_ = e.Receive(eventTurn("9"))
		waitFor(t, "event result", func() bool { return len(tr.results()) == 1 })
		if r := tr.results()[0]; r.Outcome != "noReply" || r.Reply != nil {
			t.Fatal(text, r)
		}
	}
}

type streamEvent struct {
	StreamType string `json:"streamType"`
	StreamSeq  string `json:"streamSeq"`
	Text       string `json:"text"`
	Reset      bool   `json:"reset"`
}

func streamOf(tr *memoryTransport) []streamEvent {
	var out []streamEvent
	for _, f := range tr.of("turnEvent") {
		v, _ := protocol.Decode[streamEvent](f)
		out = append(out, v)
	}
	return out
}

// The runtime's events arrive in order: text, a tool after it with the text moved into the
// thinking, and the final text. The reset is sent although it carries no text, its counter goes
// on, and thinking and tool share the process counter.
func TestResetAndInterleavedProcessEventsKeepOrderAndCounters(t *testing.T) {
	d := newDriver(func(_ context.Context, events chan<- driver.Event, _ <-chan struct{}) (driver.Outcome, error) {
		events <- driver.Event{Kind: driver.Text, Text: "Let me check"}
		time.Sleep(2 * batchInterval)
		events <- driver.Event{Kind: driver.Reasoning, Text: "Let me check\n"}
		events <- driver.Event{Kind: driver.Text, Replace: true}
		events <- driver.Event{Kind: driver.Tool, Phase: driver.ToolStart}
		events <- driver.Event{Kind: driver.Tool, Phase: driver.ToolEnd}
		events <- driver.Event{Kind: driver.Reasoning, Text: "found it"}
		events <- driver.Event{Kind: driver.Text, Text: "Done"}
		return driver.Outcome{Text: "Done"}, nil
	})
	e, tr := newEngine(t, d, Options{})
	_ = e.Receive(turn("7001", "4201"))
	waitFor(t, "result", func() bool { return len(tr.results()) == 1 })
	var got []string
	for _, v := range streamOf(tr) {
		line := v.StreamType + v.StreamSeq + ":" + v.Text
		if v.Reset {
			line += "(reset)"
		}
		got = append(got, line)
	}
	want := []string{"text1:Let me check", "thinking1:Let me check\n", "text2:(reset)", "tool2:[tool activity]\n", "thinking3:found it", "text3:Done"}
	if strings.Join(got, "|") != strings.Join(want, "|") {
		t.Fatalf("stream = %q\nwant     %q", got, want)
	}
	r := tr.results()[0]
	if r.Reply.Text != "Done" || r.Thinking == nil || !strings.Contains(r.Thinking.Text, "Let me check\n") {
		t.Fatal("the reply is the last text and the thinking keeps the earlier one", r.Reply, r.Thinking)
	}
}

// Events emitted just before the runtime returned are still in the stream and the thinking.
func TestBufferedEventsAreConsumedBeforeTheResult(t *testing.T) {
	for range 20 {
		d := newDriver(func(_ context.Context, events chan<- driver.Event, _ <-chan struct{}) (driver.Outcome, error) {
			events <- driver.Event{Kind: driver.Reasoning, Text: "late thought"}
			events <- driver.Event{Kind: driver.Text, Text: "late text"}
			return driver.Outcome{Text: "late text"}, nil
		})
		e, tr := newEngine(t, d, Options{})
		_ = e.Receive(turn("7001", "4201"))
		waitFor(t, "result", func() bool { return len(tr.results()) == 1 })
		text := ""
		for _, v := range streamOf(tr) {
			if v.StreamType == "text" {
				text += v.Text
			}
		}
		if r := tr.results()[0]; text != "late text" || r.Thinking == nil || r.Thinking.Text != "late thought" {
			t.Fatal("buffered events were lost", text, r.Thinking)
		}
	}
}

// A silent chat reply publishes nothing and keeps no thinking.
func TestSilentChatReplyKeepsNoThinking(t *testing.T) {
	d := newDriver(func(_ context.Context, events chan<- driver.Event, _ <-chan struct{}) (driver.Outcome, error) {
		events <- driver.Event{Kind: driver.Reasoning, Text: "nothing to add"}
		return driver.Outcome{Text: "Thanks.\nNO_REPLY"}, nil
	})
	e, tr := newEngine(t, d, Options{})
	_ = e.Receive(turn("7001", "4201"))
	waitFor(t, "result", func() bool { return len(tr.results()) == 1 })
	if r := tr.results()[0]; r.Outcome != "noReply" || r.Reply != nil || r.Thinking != nil {
		t.Fatal(r)
	}
}

func TestWelcomeLimitsApplyToReplies(t *testing.T) {
	e, _ := newEngine(t, newDriver(nil), Options{})
	var w protocol.Welcome
	w.RunModeCeiling = "full"
	w.Limits.MaxAttachments, w.Limits.MaxFullTextAttachments, w.Limits.MaxFileBytes = 3, 0, 1024
	e.Welcome(w)
	e.mu.Lock()
	defer e.mu.Unlock()
	if e.limits != (result.Limits{Attachments: 3, FullTextAttachments: 0, FileBytes: 1024}) {
		t.Fatal(e.limits)
	}
}

// detailDriver reports a degradation found while opening a session.
type detailDriver struct{ *testDriver }

func (detailDriver) RuntimeDetail() string { return "full mode skipped unsupported mode bypass" }

// A turn whose runtime lacks a run-mode setting still completes, and runtimeStatus says why.
func TestRuntimeDegradationIsReportedAndTheTurnCompletes(t *testing.T) {
	d := detailDriver{newDriver(nil)}
	tr := &memoryTransport{}
	e := New(context.Background(), d, tr, nil, Options{})
	t.Cleanup(e.Close)
	_ = e.Receive(turn("7001", "4201"))
	started(t, d.testDriver)
	close(d.release)
	waitFor(t, "result", func() bool { return len(tr.results()) == 1 })
	if r := tr.results()[0]; r.Outcome != "replied" {
		t.Fatal(r)
	}
	statuses := tr.of("runtimeStatus")
	last, _ := protocol.Decode[protocol.RuntimeStatus](statuses[len(statuses)-1])
	if last.State != "ready" || last.Detail != "full mode skipped unsupported mode bypass" {
		t.Fatal(last)
	}
}
