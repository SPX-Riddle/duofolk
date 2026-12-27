package native

import (
	"context"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/SPX-Riddle/duofolk/connector/internal/config"
	"github.com/SPX-Riddle/duofolk/connector/internal/driver"
	"github.com/SPX-Riddle/duofolk/connector/internal/engine"
	"github.com/SPX-Riddle/duofolk/connector/internal/protocol"
)

type frames struct {
	mu   sync.Mutex
	sent []protocol.Frame
}

func (f *frames) Send(frame protocol.Frame) error {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.sent = append(f.sent, frame)
	return nil
}

func (f *frames) of(kind string) []protocol.Frame {
	f.mu.Lock()
	defer f.mu.Unlock()
	var out []protocol.Frame
	for _, frame := range f.sent {
		if frame.Type == kind {
			out = append(out, frame)
		}
	}
	return out
}

// sessionDriver hands the engine one prepared native session.
type sessionDriver struct{ session driver.Session }

func (d sessionDriver) Start(context.Context) (driver.Info, error) {
	return driver.Info{LoggedIn: true}, nil
}
func (d sessionDriver) OpenSession(context.Context, string, string) (driver.Session, error) {
	return d.session, nil
}
func (sessionDriver) Discard(string) error       { return nil }
func (sessionDriver) Stop(context.Context) error { return nil }

// turnThroughEngine runs one chat turn of session in a real engine and returns the frames it sent.
func turnThroughEngine(t *testing.T, session driver.Session) (*frames, protocol.Result) {
	t.Helper()
	out := &frames{}
	e := engine.New(context.Background(), sessionDriver{session}, out, nil, engine.Options{Agent: config.Agent{ID: "1", Runtime: "dsh"}})
	t.Cleanup(e.Close)
	turn := protocol.Frame{Type: "turn", Data: []byte(`{"turnType":"chat","turnId":"7","contextKey":"ctx",` +
		`"conversation":{"id":"4","conversationType":"direct"},` +
		`"trigger":{"messageId":"5","conversationSeq":"6","senderId":"9","sentAt":"2026-10-30 08:00:00"},` +
		`"prompt":{"version":"1","message":"task"}}`)}
	if err := e.Receive(turn); err != nil {
		t.Fatal(err)
	}
	deadline := time.Now().Add(5 * time.Second)
	for len(out.of("turnResult")) == 0 {
		if time.Now().After(deadline) {
			t.Fatal("no result")
		}
		time.Sleep(5 * time.Millisecond)
	}
	r, err := protocol.Decode[protocol.Result](out.of("turnResult")[0])
	if err != nil {
		t.Fatal(err)
	}
	return out, r
}

// acpTurn replays updates through the real ACP driver; the chunks of one message share messageId.
func acpTurn(t *testing.T, updates ...map[string]any) driver.Session {
	t.Helper()
	sessions, _ := savedSessions(t)
	a := &ACP{Options: Options{Agent: config.Agent{Runtime: "dsh"}, Sessions: sessions}, client: &acpReplay{updates: updates}}
	s, err := a.OpenSession(context.Background(), "ctx", "full")
	if err != nil {
		t.Fatal(err)
	}
	return s
}

func chunk(message, text string) map[string]any {
	return map[string]any{"sessionUpdate": "agent_message_chunk", "messageId": message, "content": map[string]string{"type": "text", "text": text}}
}

var toolCall = map[string]any{"sessionUpdate": "tool_call", "toolCallId": "t1", "status": "completed"}

// A draft retired into the reasoning keeps its ordinary text but never its control lines, whether
// they arrived whole or split across chunks, before a tool call or a new message. The preview is
// still reset, and only the last message is the reply.
func TestRetiredDraftKeepsNoControlLinesInTheStreamOrTheResult(t *testing.T) {
	for name, updates := range map[string][]map[string]any{
		"whole line before a tool": {chunk("m1", "Let me check.\nATTACH: /tmp/private.txt\n"), toolCall, chunk("m2", "Done.")},
		"split line before a tool": {chunk("m1", "Let me check.\nAT"), chunk("m1", "TACH: /tmp/private.txt\n"), toolCall, chunk("m2", "Done.")},
		"split line before a new message": {
			chunk("m1", "Let me check.\nATT"), chunk("m1", "ACH: /tmp/pri"), chunk("m1", "vate.txt"), chunk("m2", "Done."),
		},
		"text, control lines and text": {
			chunk("m1", "Let me check.\nATTACH: /tmp/private.txt\nNO_REPLY\nstill thinking"), toolCall, chunk("m2", "Done."),
		},
	} {
		t.Run(name, func(t *testing.T) {
			out, r := turnThroughEngine(t, acpTurn(t, updates...))
			text, thinking, resets := "", "", 0
			for _, f := range out.of("turnEvent") {
				v, _ := protocol.Decode[protocol.TurnEvent](f)
				if strings.Contains(string(f.Data), "/tmp/private.txt") || strings.Contains(string(f.Data), "ATTACH") {
					t.Fatalf("a control line reached the stream: %s", f.Data)
				}
				switch {
				case v.Kind == "text" && v.Reset:
					text, resets = v.Text, resets+1
				case v.Kind == "text":
					text += v.Text
				case v.Kind == "thinking":
					thinking += v.Text
				}
			}
			if resets == 0 || text != "Done." {
				t.Fatalf("the preview must be reset and end as the reply: resets=%d preview=%q", resets, text)
			}
			if !strings.Contains(thinking, "Let me check.") || strings.Contains(thinking, "NO_REPLY") {
				t.Fatalf("thinking stream = %q", thinking)
			}
			if r.Outcome != "replied" || r.Reply.Text != "Done." || r.Thinking == nil ||
				strings.Contains(r.Thinking.Text, "/tmp/private.txt") || strings.Contains(r.Thinking.Text, "NO_REPLY") ||
				!strings.Contains(r.Thinking.Text, "Let me check.") {
				t.Fatalf("result = %+v thinking=%+v", r.Reply, r.Thinking)
			}
			if name == "text, control lines and text" && !strings.Contains(r.Thinking.Text, "still thinking") {
				t.Fatal("ordinary text after a control line was dropped", r.Thinking.Text)
			}
		})
	}
}

// A draft that held only a control line leaves nothing for the reasoning, but the preview that
// showed nothing still gets its reset, so the stream stays consistent.
func TestDraftOfOnlyAControlLineStillResets(t *testing.T) {
	out, r := turnThroughEngine(t, acpTurn(t, chunk("m1", "ATTACH: /tmp/private.txt\n"), toolCall, chunk("m2", "Done.")))
	resets := 0
	for _, f := range out.of("turnEvent") {
		v, _ := protocol.Decode[protocol.TurnEvent](f)
		if v.Kind == "thinking" && strings.Contains(v.Text, "private") {
			t.Fatal(v.Text)
		}
		if v.Reset {
			resets++
		}
	}
	if resets != 1 || r.Reply.Text != "Done." {
		t.Fatal(resets, r.Reply)
	}
}

// Text before a tool call that the turn ends on is not the reply: the engine reports noReply and
// the retired text stays in the thinking only. A blank message after the tool changes nothing.
func TestTurnEndingOnAToolHasNoReply(t *testing.T) {
	for name, session := range map[string]func(t *testing.T) driver.Session{
		"acp": func(t *testing.T) driver.Session {
			return acpTurn(t, chunk("m1", "Let me check."), toolCall)
		},
		"acp blank after tool": func(t *testing.T) driver.Session {
			return acpTurn(t, chunk("m1", "Let me check."), toolCall, chunk("m2", "  \n"))
		},
		"acp two tools": func(t *testing.T) driver.Session {
			return acpTurn(t, chunk("m1", "Let me check."), toolCall, chunk("m2", "One more."), toolCall)
		},
		"codex": func(t *testing.T) driver.Session { return codexToolEnd(t, false) },
		"codex blank after tool": func(t *testing.T) driver.Session {
			return codexToolEnd(t, true)
		},
		"pi": func(t *testing.T) driver.Session { return piToolEnd(t, "") },
		"pi blank after tool": func(t *testing.T) driver.Session {
			return piToolEnd(t, "  ")
		},
		"claude": func(t *testing.T) driver.Session { return claudeToolEnd(t) },
	} {
		t.Run(name, func(t *testing.T) {
			_, r := turnThroughEngine(t, session(t))
			if r.Outcome != "noReply" || r.Reply != nil {
				t.Fatalf("retired text became the reply: %+v %+v", r.Outcome, r.Reply)
			}
		})
	}
}

func codexToolEnd(t *testing.T, blank bool) driver.Session {
	t.Helper()
	sessions, _ := savedSessions(t)
	r := &codexReplay{done: make(chan struct{}), script: func(r *codexReplay) {
		r.emit("item/started", map[string]any{"item": map[string]any{"id": "m1", "type": "agentMessage", "phase": "final_answer"}})
		r.emit("item/agentMessage/delta", map[string]any{"itemId": "m1", "delta": "Let me check."})
		r.emit("item/completed", map[string]any{"item": map[string]string{"id": "m1", "type": "agentMessage", "phase": "final_answer", "text": "Let me check."}})
		r.emit("item/started", map[string]any{"item": map[string]any{"id": "c1", "type": "commandExecution"}})
		r.emit("item/completed", map[string]any{"item": map[string]string{"id": "c1", "type": "commandExecution"}})
		if blank {
			r.emit("item/completed", map[string]any{"item": map[string]string{"id": "m2", "type": "agentMessage", "phase": "final_answer", "text": " "}})
		}
		r.emit("turn/completed", map[string]any{"turn": map[string]any{"id": "turn-1", "status": "completed"}})
	}}
	c := &Codex{Options: Options{Sessions: sessions}, client: r}
	s, err := c.OpenSession(context.Background(), "ctx", "full")
	if err != nil {
		t.Fatal(err)
	}
	return s
}

func piToolEnd(t *testing.T, after string) driver.Session {
	t.Helper()
	end := func(text string) map[string]any {
		return map[string]any{"type": "message_end", "message": map[string]any{"role": "assistant", "content": []map[string]string{{"type": "text", "text": text}}}}
	}
	frames := []map[string]any{
		{"type": "response", "command": "prompt", "success": true},
		{"type": "message_update", "assistantMessageEvent": map[string]string{"type": "text_delta", "delta": "Let me check."}},
		end("Let me check."),
		{"type": "tool_execution_start"},
		{"type": "tool_execution_end"},
	}
	if after != "" {
		frames = append(frames, end(after))
	}
	replayFile(t, append(frames, map[string]any{"type": "agent_settled"})...)
	return &piSession{process: fixtureProcess(t), id: "fixture"}
}

// Claude's result repeats the last text it produced, even when that text preceded the final tool.
func claudeToolEnd(t *testing.T) driver.Session {
	t.Helper()
	replayFile(t,
		map[string]any{"type": "stream_event", "event": map[string]any{"type": "content_block_delta", "delta": map[string]string{"type": "text_delta", "text": "Let me check."}}},
		map[string]any{"type": "stream_event", "event": map[string]any{"type": "content_block_start", "content_block": map[string]string{"type": "tool_use"}}},
		map[string]any{"type": "user", "message": map[string]any{"content": []map[string]string{{"type": "tool_result"}}}},
		map[string]any{"type": "result", "result": "Let me check.", "is_error": false},
	)
	return &claudeSession{process: fixtureProcess(t), id: "fixture"}
}
