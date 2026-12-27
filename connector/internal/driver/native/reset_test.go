package native

import (
	"context"
	"encoding/json"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/SPX-Riddle/duofolk/connector/internal/config"
	"github.com/SPX-Riddle/duofolk/connector/internal/driver"
)

// streamed renders the events of a turn as one line each, in order.
func streamed(events chan driver.Event) []string {
	close(events)
	var out []string
	for e := range events {
		switch {
		case e.Kind == driver.Text && e.Replace:
			out = append(out, "reset:"+e.Text)
		case e.Kind == driver.Text:
			out = append(out, "text:"+e.Text)
		case e.Kind == driver.Reasoning:
			out = append(out, "reasoning:"+e.Text)
		case e.Kind == driver.Tool && e.Phase == driver.ToolStart:
			out = append(out, "tool")
		}
	}
	return out
}

// Text before a tool call is streamed, then moved into the reasoning with a reset; the reply is
// only the text after the last tool call.
func checkReset(t *testing.T, events []string, out driver.Outcome) {
	t.Helper()
	want := []string{"text:Let me check.", "reasoning:Let me check.\n", "reset:", "tool", "text:Done."}
	if strings.Join(events, "|") != strings.Join(want, "|") {
		t.Fatalf("events = %q, want %q", events, want)
	}
	if out.Text != "Done." {
		t.Fatalf("reply = %q, want only the last message", out.Text)
	}
}

func TestACPTextBeforeAToolMovesToReasoning(t *testing.T) {
	sessions, _ := savedSessions(t)
	chunk := func(text string) map[string]any {
		return map[string]any{"sessionUpdate": "agent_message_chunk", "messageId": "m1", "content": map[string]string{"type": "text", "text": text}}
	}
	r := &acpReplay{updates: []map[string]any{
		chunk("Let me check."),
		{"sessionUpdate": "tool_call", "toolCallId": "t1", "status": "in_progress"},
		{"sessionUpdate": "tool_call_update", "toolCallId": "t1", "status": "completed"},
		chunk("Done."),
	}}
	a := &ACP{Options: Options{Agent: config.Agent{Runtime: "dsh"}, Sessions: sessions}, client: r}
	s, err := a.OpenSession(context.Background(), "context", "full")
	if err != nil {
		t.Fatal(err)
	}
	events := make(chan driver.Event, 32)
	out, err := s.Run(context.Background(), driver.Input{Message: "task"}, events)
	if err != nil {
		t.Fatal(err)
	}
	checkReset(t, streamed(events), out)
}

// A new assistant message retires the previous one even without a tool call between them.
func TestACPNewAssistantMessageResetsThePreview(t *testing.T) {
	sessions, _ := savedSessions(t)
	r := &acpReplay{chunks: []string{"first", "second"}, chunkIDs: []string{"m1", "m2"}}
	a := &ACP{Options: Options{Agent: config.Agent{Runtime: "dsh"}, Sessions: sessions}, client: r}
	s, err := a.OpenSession(context.Background(), "context", "full")
	if err != nil {
		t.Fatal(err)
	}
	events := make(chan driver.Event, 32)
	out, err := s.Run(context.Background(), driver.Input{Message: "task"}, events)
	got := strings.Join(streamed(events), "|")
	if err != nil || out.Text != "second" || got != "text:first|reasoning:first\n|reset:|text:second" {
		t.Fatal(out.Text, got, err)
	}
}

func replayFile(t *testing.T, frames ...map[string]any) {
	t.Helper()
	var lines strings.Builder
	for _, frame := range frames {
		b, _ := json.Marshal(frame)
		lines.Write(b)
		lines.WriteByte('\n')
	}
	path := filepath.Join(t.TempDir(), "frames.jsonl")
	if err := os.WriteFile(path, []byte(lines.String()), 0600); err != nil {
		t.Fatal(err)
	}
	t.Setenv("DUOFOLK_REPLAY_FILE", path)
}

func TestClaudeTextBeforeAToolMovesToReasoning(t *testing.T) {
	delta := func(text string) map[string]any {
		return map[string]any{"type": "stream_event", "event": map[string]any{"type": "content_block_delta", "delta": map[string]string{"type": "text_delta", "text": text}}}
	}
	replayFile(t,
		map[string]any{"type": "stream_event", "event": map[string]any{"type": "message_start"}},
		delta("Let me check."),
		map[string]any{"type": "stream_event", "event": map[string]any{"type": "content_block_start", "content_block": map[string]string{"type": "tool_use"}}},
		map[string]any{"type": "user", "message": map[string]any{"content": []map[string]string{{"type": "tool_result"}}}},
		map[string]any{"type": "stream_event", "event": map[string]any{"type": "message_start"}},
		delta("Done."),
		map[string]any{"type": "result", "result": "Done.", "is_error": false},
	)
	s := &claudeSession{process: fixtureProcess(t), id: "fixture"}
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	events := make(chan driver.Event, 32)
	out, err := s.Run(ctx, driver.Input{Message: "task"}, events)
	if err != nil {
		t.Fatal(err)
	}
	checkReset(t, streamed(events), out)
}

func TestPiTextBeforeAToolMovesToReasoning(t *testing.T) {
	delta := func(text string) map[string]any {
		return map[string]any{"type": "message_update", "assistantMessageEvent": map[string]string{"type": "text_delta", "delta": text}}
	}
	end := func(text string) map[string]any {
		return map[string]any{"type": "message_end", "message": map[string]any{"role": "assistant", "content": []map[string]string{{"type": "text", "text": text}}}}
	}
	replayFile(t,
		map[string]any{"type": "response", "command": "prompt", "success": true},
		delta("Let me check."),
		end("Let me check."),
		map[string]any{"type": "tool_execution_start"},
		map[string]any{"type": "tool_execution_end"},
		delta("Done."),
		end("Done."),
		map[string]any{"type": "agent_settled"},
	)
	s := &piSession{process: fixtureProcess(t), id: "fixture"}
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	events := make(chan driver.Event, 32)
	out, err := s.Run(ctx, driver.Input{Message: "task"}, events)
	if err != nil {
		t.Fatal(err)
	}
	checkReset(t, streamed(events), out)
}

// Codex keeps commentary in the reasoning; a final answer followed by a tool and another final
// answer follows the same reset rule, and the reply is the last final answer.
func TestCodexEarlierFinalAnswerIsResetByALaterOne(t *testing.T) {
	sessions, _ := savedSessions(t)
	answer := func(r *codexReplay, id, text string) {
		r.emit("item/started", map[string]any{"item": map[string]any{"id": id, "type": "agentMessage", "phase": "final_answer"}})
		r.emit("item/agentMessage/delta", map[string]any{"itemId": id, "delta": text})
		r.emit("item/completed", map[string]any{"item": map[string]string{"id": id, "type": "agentMessage", "phase": "final_answer", "text": text}})
	}
	r := &codexReplay{done: make(chan struct{}), script: func(r *codexReplay) {
		answer(r, "m1", "Let me check.")
		r.emit("item/started", map[string]any{"item": map[string]any{"id": "c1", "type": "commandExecution"}})
		r.emit("item/completed", map[string]any{"item": map[string]string{"id": "c1", "type": "commandExecution"}})
		answer(r, "m2", "Done.")
		r.emit("turn/completed", map[string]any{"turn": map[string]any{"id": "turn-1", "status": "completed"}})
	}}
	c := &Codex{Options: Options{Sessions: sessions}, client: r}
	session, err := c.OpenSession(context.Background(), "context", "full")
	if err != nil {
		t.Fatal(err)
	}
	events := make(chan driver.Event, 32)
	out, err := session.Run(context.Background(), driver.Input{Message: "task"}, events)
	if err != nil {
		t.Fatal(err)
	}
	checkReset(t, streamed(events), out)
}
