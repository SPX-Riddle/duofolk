package native

import (
	"context"
	"strings"
	"testing"

	"github.com/SPX-Riddle/duofolk/connector/internal/driver"
	"github.com/SPX-Riddle/duofolk/connector/internal/protocol"
)

// codexStep is one item of a Codex turn: a message with the phase its start and its completion
// carry, or a tool call when tool is set.
type codexStep struct {
	id, started, completed, text string
	tool                         bool
}

func codexTurn(t *testing.T, steps ...codexStep) driver.Session {
	t.Helper()
	sessions, _ := savedSessions(t)
	phase := func(v string) any {
		if v == "" {
			return nil
		}
		return v
	}
	r := &codexReplay{done: make(chan struct{}), script: func(r *codexReplay) {
		for _, s := range steps {
			if s.tool {
				r.emit("item/started", map[string]any{"item": map[string]any{"id": s.id, "type": "commandExecution"}})
				r.emit("item/completed", map[string]any{"item": map[string]any{"id": s.id, "type": "commandExecution"}})
				continue
			}
			r.emit("item/started", map[string]any{"item": map[string]any{"id": s.id, "type": "agentMessage", "phase": phase(s.started)}})
			r.emit("item/agentMessage/delta", map[string]any{"itemId": s.id, "delta": s.text})
			r.emit("item/completed", map[string]any{"item": map[string]any{"id": s.id, "type": "agentMessage", "phase": phase(s.completed), "text": s.text}})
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

// streams returns the preview the text events leave and the thinking stream.
func streams(out *frames) (preview, thinking string) {
	for _, f := range out.of("turnEvent") {
		v, _ := protocol.Decode[protocol.TurnEvent](f)
		switch {
		case v.Kind == "text" && v.Reset:
			preview = v.Text
		case v.Kind == "text":
			preview += v.Text
		case v.Kind == "thinking":
			thinking += v.Text
		}
	}
	return preview, thinking
}

// Commentary is reasoning, whichever event carries its phase; it never becomes the reply or the
// live text. Only a final answer, or a message without any phase, can be the reply.
func TestCodexCommentaryIsNeverTheReply(t *testing.T) {
	answer := func(id, text string) codexStep {
		return codexStep{id: id, started: "final_answer", completed: "final_answer", text: text}
	}
	commentary := func(id, text string) codexStep {
		return codexStep{id: id, started: "commentary", completed: "commentary", text: text}
	}
	tool := codexStep{id: "tool", tool: true}
	for name, c := range map[string]struct {
		steps     []codexStep
		reply     string
		reasoning string
	}{
		"only commentary":                    {[]codexStep{commentary("c1", "Looking around.")}, "", "Looking around."},
		"commentary then answer":             {[]codexStep{commentary("c1", "Looking around."), answer("m1", "Done.")}, "Done.", "Looking around."},
		"answer, tool, commentary":           {[]codexStep{answer("m1", "Let me check."), tool, commentary("c1", "Checking tool results.")}, "", "Checking tool results."},
		"answer, tool, commentary, answer":   {[]codexStep{answer("m1", "Let me check."), tool, commentary("c1", "Checking."), answer("m2", "Done.")}, "Done.", "Let me check."},
		"answer, tool":                       {[]codexStep{answer("m1", "Let me check."), tool}, "", "Let me check."},
		"commentary known only at the end":   {[]codexStep{{id: "c1", completed: "commentary", text: "Looking around."}}, "", "Looking around."},
		"commentary known only at the start": {[]codexStep{{id: "c1", started: "commentary", text: "Looking around."}}, "", "Looking around."},
		"answer known only at the start":     {[]codexStep{{id: "m1", started: "final_answer", text: "Done."}}, "Done.", ""},
		"message without any phase":          {[]codexStep{{id: "m1", text: "Done."}}, "Done.", ""},
		"two answers":                        {[]codexStep{answer("m1", "First."), answer("m2", "Done.")}, "Done.", "First."},
	} {
		t.Run(name, func(t *testing.T) {
			out, r := turnThroughEngine(t, codexTurn(t, c.steps...))
			preview, thinking := streams(out)
			if c.reply == "" {
				if r.Outcome != "noReply" || r.Reply != nil || r.Thinking != nil {
					t.Fatalf("want noReply without thinking: %s %+v %+v", r.Outcome, r.Reply, r.Thinking)
				}
				if strings.TrimSpace(preview) != "" {
					t.Fatalf("the live text kept %q", preview)
				}
			} else if r.Outcome != "replied" || r.Reply.Text != c.reply {
				t.Fatalf("reply = %s %+v, want %q", r.Outcome, r.Reply, c.reply)
			}
			// A message without a phase is only known as a reply at the end, so it is not streamed.
			if c.reply != "" && name != "message without any phase" && preview != c.reply {
				t.Fatalf("the live text ended as %q, want %q", preview, c.reply)
			}
			if !strings.Contains(thinking, c.reasoning) {
				t.Fatalf("thinking %q misses %q", thinking, c.reasoning)
			}
			if strings.Contains(preview, "Checking") || strings.Contains(preview, "Looking") {
				t.Fatalf("commentary reached the live text: %q", preview)
			}
		})
	}
}

// After a tool, whitespace from Claude is not reply text: a result that repeats the retired draft
// is no reply. Text after the whitespace still is.
func TestClaudeWhitespaceAfterAToolDoesNotRestoreTheDraft(t *testing.T) {
	delta := func(text string) map[string]any {
		return map[string]any{"type": "stream_event", "event": map[string]any{"type": "content_block_delta", "delta": map[string]string{"type": "text_delta", "text": text}}}
	}
	turnWith := func(after []string, result map[string]any) []map[string]any {
		frames := []map[string]any{
			delta("Let me check."),
			{"type": "stream_event", "event": map[string]any{"type": "content_block_start", "content_block": map[string]string{"type": "tool_use"}}},
			{"type": "user", "message": map[string]any{"content": []map[string]string{{"type": "tool_result"}}}},
		}
		for _, text := range after {
			frames = append(frames, delta(text))
		}
		return append(frames, result)
	}
	repeat := map[string]any{"type": "result", "result": "Let me check.", "is_error": false}
	for name, c := range map[string]struct {
		frames  []map[string]any
		outcome string
		reply   string
	}{
		"nothing after the tool":  {turnWith(nil, repeat), "noReply", ""},
		"spaces":                  {turnWith([]string{"  "}, repeat), "noReply", ""},
		"newlines":                {turnWith([]string{"\n\n"}, repeat), "noReply", ""},
		"tabs":                    {turnWith([]string{"\t"}, repeat), "noReply", ""},
		"mixed whitespace":        {turnWith([]string{" \t", "\n "}, repeat), "noReply", ""},
		"whitespace then text":    {turnWith([]string{"  ", "Done."}, map[string]any{"type": "result", "result": "Done.", "is_error": false}), "replied", "Done."},
		"a new reply":             {turnWith([]string{"Done."}, map[string]any{"type": "result", "result": "Done.", "is_error": false}), "replied", "Done."},
		"an error after the tool": {turnWith([]string{"  "}, map[string]any{"type": "result", "is_error": true, "errors": []string{"provider failed"}}), "failed", ""},
	} {
		t.Run(name, func(t *testing.T) {
			replayFile(t, c.frames...)
			_, r := turnThroughEngine(t, &claudeSession{process: fixtureProcess(t), id: "fixture"})
			if r.Outcome != c.outcome {
				t.Fatalf("outcome %s, want %s: %+v %+v", r.Outcome, c.outcome, r.Reply, r.Error)
			}
			if c.reply != "" && (r.Reply == nil || r.Reply.Text != c.reply) {
				t.Fatalf("reply %+v, want %q", r.Reply, c.reply)
			}
			if c.outcome == "failed" && (r.Error == nil || r.Error.Message != "provider failed") {
				t.Fatalf("the runtime error was lost: %+v", r.Error)
			}
		})
	}
}
