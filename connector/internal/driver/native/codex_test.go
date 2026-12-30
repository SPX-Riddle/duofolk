package native

import (
	"context"
	"encoding/json"
	"errors"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/SPX-Riddle/duofolk/connector/internal/driver"
	"github.com/SPX-Riddle/duofolk/connector/internal/protocol"
	"github.com/SPX-Riddle/duofolk/connector/internal/rpc"
	"github.com/SPX-Riddle/duofolk/connector/internal/store"
)

type codexReplay struct {
	completedThread                           string
	threadID                                  string
	handler                                   func(rpc.Message)
	done                                      chan struct{}
	methods, inputs                           []string
	threadStartError, startError, resumeError error
	status                                    string
	turnError                                 map[string]string
	// When set, turn/start closes started and then waits for gate, so the turn is in progress.
	started, gate chan struct{}
	closed        bool
	// script replaces the default reply notifications of turn/start; a scripted turn completes
	// only when interrupted.
	script     func(r *codexReplay)
	terminals  []map[string]string
	terminated []string
	// ignoreInterrupt accepts turn/interrupt without ever completing the turn.
	ignoreInterrupt bool
}

func (r *codexReplay) Call(_ context.Context, method string, params, response any) error {
	r.methods = append(r.methods, method)
	p, _ := params.(map[string]any)
	if values, ok := params.(map[string]string); ok {
		p = map[string]any{}
		for k, v := range values {
			p[k] = v
		}
	}
	var result any
	switch method {
	case "thread/start", "thread/resume":
		if _, ok := p["developerInstructions"]; ok {
			return errors.New("the platform message carries the rules; no developer instructions")
		}
		if method == "thread/resume" && r.resumeError != nil {
			return r.resumeError
		}
		if method == "thread/start" && r.threadStartError != nil {
			return r.threadStartError
		}
		id := "original-thread"
		if method == "thread/start" {
			id = "new-thread"
		}
		if method == "thread/resume" {
			id = p["threadId"].(string)
		}
		thread := map[string]any{"id": id, "turns": []any{}}
		if method == "thread/resume" && r.completedThread == id {
			thread["turns"] = []map[string]string{{"id": "turn-1", "status": "completed"}}
		}
		result = map[string]any{"thread": thread, "model": "test-model"}
	case "turn/start":
		r.threadID = p["threadId"].(string)
		r.inputs = append(r.inputs, p["input"].([]map[string]string)[0]["text"])
		if r.startError != nil {
			return r.startError
		}
		if r.gate != nil {
			close(r.started)
			<-r.gate
		}
		result = map[string]any{"turn": map[string]string{"id": "turn-1"}}
		if r.script != nil {
			r.script(r)
			break
		}
		r.emit(
			"item/completed",
			map[string]any{"item": map[string]string{"type": "agentMessage", "text": "reply", "phase": "final_answer"}},
		)
		status := r.status
		if status == "" {
			status = "completed"
			r.completedThread = r.threadID
		}
		r.emit("turn/completed", map[string]any{"turn": map[string]any{"id": "turn-1", "status": status, "error": r.turnError}})
	case "turn/interrupt":
		if !r.ignoreInterrupt {
			r.emit("turn/completed", map[string]any{"turn": map[string]any{"id": "turn-1", "status": "interrupted"}})
		}
		result = map[string]any{}
	case "thread/backgroundTerminals/list":
		result = map[string]any{"data": r.terminals}
	case "thread/backgroundTerminals/terminate":
		r.terminated = append(r.terminated, p["processId"].(string))
		result = map[string]any{"terminated": true}
	default:
		return errors.New("unexpected RPC method")
	}
	if response == nil {
		return nil
	}
	b, _ := json.Marshal(result)
	return json.Unmarshal(b, response)
}
func (r *codexReplay) emit(method string, params map[string]any) {
	params["threadId"] = r.threadID
	b, _ := json.Marshal(params)
	r.handler(rpc.Message{Method: method, Params: b})
}
func (r *codexReplay) Handle(_ string, h func(rpc.Message)) { r.handler = h }
func (r *codexReplay) Done() <-chan struct{}                { return r.done }
func (r *codexReplay) Close() error                         { r.closed = true; return nil }
func savedSessions(t *testing.T) (*store.Sessions, string) {
	t.Helper()
	path := filepath.Join(t.TempDir(), "sessions.json")
	s, err := store.OpenSessions(path)
	if err != nil {
		t.Fatal(err)
	}
	if err = s.Put("context", store.Mapping{ID: "original-thread"}); err != nil {
		t.Fatal(err)
	}
	return s, path
}
func TestCodexSendsHistoryOnlyToANewThread(t *testing.T) {
	sessions, path := savedSessions(t)
	if err := sessions.Put("context", store.Mapping{ID: "original-thread", LastTurnID: "turn-1"}); err != nil {
		t.Fatal(err)
	}
	r := &codexReplay{done: make(chan struct{}), completedThread: "original-thread"}
	c := &Codex{Options: Options{Sessions: sessions}, client: r}
	input := driver.Input{Message: "# duofolk direct message\nTask", MessageWithHistory: "# duofolk direct message\nHistory\nTask"}
	session, err := c.OpenSession(context.Background(), "context", "full")
	if err != nil {
		t.Fatal(err)
	}
	if r.methods[0] != "thread/resume" {
		t.Fatal(r.methods)
	}
	if _, err = session.Run(context.Background(), input, make(chan driver.Event, 8)); err != nil {
		t.Fatal(err)
	}
	if r.inputs[0] != input.Message {
		t.Fatal("a resumed thread already holds the conversation", r.inputs)
	}
	fresh, err := c.OpenSession(context.Background(), "other", "full")
	if err != nil {
		t.Fatal(err)
	}
	for range 2 {
		if _, err = fresh.Run(context.Background(), input, make(chan driver.Event, 8)); err != nil {
			t.Fatal(err)
		}
	}
	if r.inputs[1] != input.MessageWithHistory || r.inputs[2] != input.Message {
		t.Fatal("only the first input of a new thread carries the history", r.inputs)
	}
	// A connector restart reloads the persisted mappings and has no live thread in memory.
	c.Sessions, err = store.OpenSessions(path)
	c.live = nil
	if err != nil {
		t.Fatal(err)
	}
	if _, err = c.OpenSession(context.Background(), "other", "full"); err != nil {
		t.Fatal(err)
	}
	if r.methods[len(r.methods)-1] != "thread/resume" {
		t.Fatal("a saved thread did not resume", r.methods)
	}
	m, ok := c.Sessions.Get("other")
	if !ok || m.ID != "new-thread" {
		t.Fatal(m)
	}
}
func TestCodexFailedNewThreadKeepsMapping(t *testing.T) {
	sessions, _ := savedSessions(t)
	r := &codexReplay{
		done:             make(chan struct{}),
		resumeError:      &rpc.Error{Code: -32000, Message: "thread not found"},
		threadStartError: errors.New("temporary failure"),
	}
	c := &Codex{Options: Options{Sessions: sessions}, client: r}
	if _, err := c.OpenSession(context.Background(), "context", "full"); err == nil {
		t.Fatal("expected failure")
	}
	m, _ := sessions.Get("context")
	if m.ID != "original-thread" {
		t.Fatal("mapping changed before successful creation")
	}
	r.threadStartError = nil
	if _, err := c.OpenSession(context.Background(), "context", "full"); err != nil {
		t.Fatal(err)
	}
	if strings.Join(r.methods, ",") != "thread/resume,thread/start,thread/resume,thread/start" {
		t.Fatal(r.methods)
	}
}
func TestCodexTemporaryResumeFailureDoesNotCreateThread(t *testing.T) {
	sessions, _ := savedSessions(t)
	r := &codexReplay{done: make(chan struct{}), resumeError: errors.New("temporarily unavailable")}
	c := &Codex{Options: Options{Sessions: sessions}, client: r}
	if _, err := c.OpenSession(context.Background(), "context", "full"); err == nil {
		t.Fatal("expected failure")
	}
	if len(r.methods) != 1 || r.methods[0] != "thread/resume" {
		t.Fatal(r.methods)
	}
}
func TestCodexMissingThreadRecovers(t *testing.T) {
	sessions, _ := savedSessions(t)
	r := &codexReplay{done: make(chan struct{}), resumeError: &rpc.Error{Code: -32000, Message: "thread not found"}}
	c := &Codex{Options: Options{Sessions: sessions}, client: r}
	if _, err := c.OpenSession(context.Background(), "context", "full"); err != nil {
		t.Fatal(err)
	}
	if len(r.methods) != 2 || r.methods[1] != "thread/start" {
		t.Fatal(r.methods)
	}
}
func TestCodexRejectedResumeStartsNewThread(t *testing.T) {
	for _, message := range []string{
		"Failed to create session: thread-store conflict: thread original-thread already has an active writer",
		"failed to read rollout: permission denied",
	} {
		sessions, _ := savedSessions(t)
		r := &codexReplay{done: make(chan struct{}), resumeError: &rpc.Error{Code: -32000, Message: message}}
		c := &Codex{Options: Options{Sessions: sessions}, client: r}
		if _, err := c.OpenSession(context.Background(), "context", "full"); err != nil {
			t.Fatal(err)
		}
		if len(r.methods) != 2 || r.methods[1] != "thread/start" {
			t.Fatal(message, r.methods)
		}
		if m, _ := sessions.Get("context"); m.ID != "new-thread" {
			t.Fatal("mapping was not moved to the new thread", m)
		}
	}
}

func TestCodexApprovalRejectionsMatchEachResponseSchema(t *testing.T) {
	for method, expected := range map[string]string{
		"item/commandExecution/requestApproval": `{"decision":"cancel"}`,
		"item/fileChange/requestApproval":       `{"decision":"cancel"}`,
		"item/permissions/requestApproval":      `{"permissions":{},"scope":"turn"}`,
		"item/tool/requestUserInput":            `{"answers":{}}`,
		"mcpServer/elicitation/request":         `{"action":"decline"}`,
	} {
		response, failure := codexRequestRejection(method)
		data, err := json.Marshal(response)
		if err != nil || failure != nil || string(data) != expected {
			t.Fatal(method, string(data), failure, err)
		}
	}
	if _, failure := codexRequestRejection("unknown"); failure == nil || failure.Code != -32601 {
		t.Fatal("unknown server request received an invalid approval-shaped response")
	}
}

func TestCodexTurnFailureKeepsRuntimeErrorText(t *testing.T) {
	sessions, _ := savedSessions(t)
	r := &codexReplay{
		done:      make(chan struct{}),
		status:    "failed",
		turnError: map[string]string{"message": "You've hit your usage limit.", "additionalDetails": "Try again at 11:00."},
	}
	c := &Codex{Options: Options{Sessions: sessions}, client: r}
	session, err := c.OpenSession(context.Background(), "context", "full")
	if err != nil {
		t.Fatal(err)
	}
	_, err = session.Run(context.Background(), driver.Input{Message: "task"}, make(chan driver.Event, 8))
	var failure *protocol.Error
	if !errors.As(err, &failure) || failure.Message != "You've hit your usage limit.\nTry again at 11:00." {
		t.Fatal(err)
	}
}

// Some models give an agent message its phase only when it completes.
func TestCodexMessagesWithoutAStartPhaseAreClassifiedOnCompletion(t *testing.T) {
	sessions, _ := savedSessions(t)
	message := func(r *codexReplay, id, phase string, deltas ...string) {
		r.emit("item/started", map[string]any{"item": map[string]any{"id": id, "type": "agentMessage", "phase": nil}})
		text := ""
		for _, d := range deltas {
			r.emit("item/agentMessage/delta", map[string]any{"itemId": id, "delta": d})
			text += d
		}
		r.emit("item/completed", map[string]any{"item": map[string]string{"id": id, "type": "agentMessage", "phase": phase, "text": text}})
	}
	r := &codexReplay{done: make(chan struct{}), script: func(r *codexReplay) {
		message(r, "m1", "commentary", "Checking ", "the files")
		message(r, "m2", "final_answer", "Hel", "lo")
		r.emit("turn/completed", map[string]any{"turn": map[string]any{"id": "turn-1", "status": "completed"}})
	}}
	c := &Codex{Options: Options{Sessions: sessions}, client: r}
	session, err := c.OpenSession(context.Background(), "context", "full")
	if err != nil {
		t.Fatal(err)
	}
	events := make(chan driver.Event, 16)
	out, err := session.Run(context.Background(), driver.Input{Message: "task"}, events)
	close(events)
	if err != nil || out.Text != "Hello" {
		t.Fatal(out, err)
	}
	got := map[driver.EventKind]string{}
	for e := range events {
		got[e.Kind] += e.Text
	}
	if got[driver.Reasoning] != "Checking the files" || got[driver.Text] != "Hello" {
		t.Fatal("messages were not classified by their final phase", got)
	}
}

func TestCodexStopEndsOnlyTheCommandsOfTheStoppedTurn(t *testing.T) {
	sessions, _ := savedSessions(t)
	r := &codexReplay{
		done:      make(chan struct{}),
		terminals: []map[string]string{{"itemId": "cmd-1", "processId": "41"}, {"itemId": "earlier-turn", "processId": "7"}},
		script: func(r *codexReplay) {
			r.emit("item/started", map[string]any{"item": map[string]string{"id": "cmd-1", "type": "commandExecution"}})
		},
	}
	c := &Codex{Options: Options{Sessions: sessions}, client: r}
	session, err := c.OpenSession(context.Background(), "context", "full")
	if err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithCancel(context.Background())
	events := make(chan driver.Event, 16)
	go func() {
		for e := range events {
			if e.Kind == driver.Tool && e.Phase == driver.ToolStart {
				cancel()
			}
		}
	}()
	_, err = session.Run(ctx, driver.Input{Message: "loop"}, events)
	close(events)
	if !errors.Is(err, context.Canceled) {
		t.Fatal("the turn was not stopped", err)
	}
	if len(r.terminated) != 1 || r.terminated[0] != "41" {
		t.Fatal("the stop must end the stopped turn's command and nothing else", r.terminated, r.methods)
	}
}

// The app server runs the Agent's other threads: an unconfirmed stop leaves it running, and the
// discarded context gets a new thread while the others resume theirs.
func TestCodexUnconfirmedStopKeepsTheAppServerAndDiscardStartsANewThread(t *testing.T) {
	defer func(wait time.Duration) { stopConfirmWait = wait }(stopConfirmWait)
	stopConfirmWait = 20 * time.Millisecond
	sessions, _ := savedSessions(t)
	r := &codexReplay{done: make(chan struct{}), ignoreInterrupt: true, script: func(*codexReplay) {}}
	c := &Codex{Options: Options{Sessions: sessions}, client: r}
	for _, key := range []string{"stopped", "other"} {
		if _, err := c.OpenSession(context.Background(), key, "full"); err != nil {
			t.Fatal(err)
		}
	}
	session, _ := c.OpenSession(context.Background(), "stopped", "full")
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	_, err := session.Run(ctx, driver.Input{Message: "loop"}, make(chan driver.Event, 16))
	if !errors.Is(err, driver.ErrStopUnconfirmed) || r.closed {
		t.Fatal("an unconfirmed stop must be reported without closing the app server", err, r.closed)
	}
	if err = c.Discard("stopped"); err != nil {
		t.Fatal(err)
	}
	c.live = nil // as after a restart: every context goes through its mapping
	r.methods = nil
	for _, key := range []string{"stopped", "other"} {
		if _, err = c.OpenSession(context.Background(), key, "full"); err != nil {
			t.Fatal(err)
		}
	}
	if strings.Join(r.methods, ",") != "thread/start,thread/resume" {
		t.Fatal(r.methods)
	}
}
