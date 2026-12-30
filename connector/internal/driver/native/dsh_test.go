package native

import (
	"context"
	"encoding/json"
	"errors"
	"os"
	"strings"
	"testing"
	"time"

	"github.com/SPX-Riddle/duofolk/connector/internal/config"
	"github.com/SPX-Riddle/duofolk/connector/internal/driver"
	"github.com/SPX-Riddle/duofolk/connector/internal/rpc"
	"github.com/SPX-Riddle/duofolk/connector/internal/store"
)

type acpReplay struct {
	methods []string
	inputs  []string
	handler func(rpc.Message)
	fail    error
	refuse  map[string]error
	done    chan struct{}
	closed  bool
	chunks  []string
	// chunkIDs, when it has an entry for a chunk, sends that chunk with the entry as its messageId.
	chunkIDs []string
	// When promptGate is set, session/prompt closes promptStarted and waits for promptGate, so
	// the turn is in progress; session/cancel opens the gate. promptErr makes session/prompt fail.
	promptStarted, promptGate chan struct{}
	promptErr                 error
	// stopReason replaces end_turn; runningTool reports a tool call that never finishes.
	stopReason  string
	runningTool bool
	// ignoreCancel keeps the prompt running after session/cancel, until its call is abandoned.
	ignoreCancel bool
	// session replaces the result of session/new; params records the parameters of each call.
	session any
	params  []any
	// updates are sent as session/update before the chunks.
	updates []map[string]any
}

func (r *acpReplay) Call(ctx context.Context, method string, params, response any) error {
	r.methods = append(r.methods, method)
	r.params = append(r.params, params)
	if r.fail != nil {
		return r.fail
	}
	if err := r.refuse[method]; err != nil {
		return err
	}
	var result any
	switch method {
	case "session/new":
		result = map[string]string{"sessionId": "new-session"}
		if r.session != nil {
			result = r.session
		}
	case "session/load", "session/resume":
		result = map[string]string{}
	case "session/set_config_option", "session/set_mode":
		result = map[string]string{}
	case "session/prompt":
		r.inputs = append(r.inputs, params.(map[string]any)["prompt"].([]map[string]any)[0]["text"].(string))
		if r.runningTool {
			data, _ := json.Marshal(map[string]any{
				"sessionId": params.(map[string]any)["sessionId"],
				"update":    map[string]any{"sessionUpdate": "tool_call", "toolCallId": "tool-1", "status": "in_progress"},
			})
			r.handler(rpc.Message{Method: "session/update", Params: data})
		}
		if r.promptGate != nil {
			close(r.promptStarted)
			select {
			case <-r.promptGate:
			case <-ctx.Done():
				return ctx.Err()
			}
		}
		if r.promptErr != nil {
			return r.promptErr
		}
		for _, update := range r.updates {
			data, _ := json.Marshal(map[string]any{"sessionId": params.(map[string]any)["sessionId"], "update": update})
			r.handler(rpc.Message{Method: "session/update", Params: data})
		}
		for i, chunk := range r.chunks {
			update := map[string]any{"sessionUpdate": "agent_message_chunk", "content": map[string]string{"type": "text", "text": chunk}}
			if i < len(r.chunkIDs) && r.chunkIDs[i] != "" {
				update["messageId"] = r.chunkIDs[i]
			}
			data, _ := json.Marshal(map[string]any{"sessionId": params.(map[string]any)["sessionId"], "update": update})
			r.handler(rpc.Message{Method: "session/update", Params: data})
		}
		result = map[string]string{"stopReason": "end_turn"}
		if r.stopReason != "" {
			result = map[string]string{"stopReason": r.stopReason}
		}
	default:
		return errors.New("unexpected method")
	}
	data, _ := json.Marshal(result)
	if response == nil {
		return nil
	}
	return json.Unmarshal(data, response)
}

func TestACPTextStreamsAndOversizeFails(t *testing.T) {
	for _, oversized := range []bool{false, true} {
		sessions, _ := savedSessions(t)
		r := &acpReplay{chunks: []string{"private draft"}}
		if oversized {
			r.chunks = []string{strings.Repeat("x", 20<<20), "exceeds"}
		}
		a := &ACP{Options: Options{Agent: config.Agent{Runtime: "dsh"}, Sessions: sessions}, client: r}
		session, err := a.OpenSession(context.Background(), "context", "full")
		if err != nil {
			t.Fatal(err)
		}
		events := make(chan driver.Event, 8)
		out, err := session.Run(context.Background(), driver.Input{Message: "task"}, events)
		if oversized {
			if err == nil || !strings.Contains(err.Error(), "MESSAGE_TOO_LONG") {
				t.Fatal("oversized text silently truncated", err)
			}
		} else if err != nil || out.Text != "private draft" {
			t.Fatal(out, err)
		}
		close(events)
		preview := ""
		for event := range events {
			if event.Kind != driver.Text || event.Replace {
				t.Fatal("a reply chunk must stream as text", event.Kind)
			}
			preview += event.Text
		}
		// The chunk over the limit is not streamed either.
		if want := map[bool]string{false: "private draft", true: r.chunks[0]}[oversized]; preview != want {
			t.Fatal("streamed text differs from the reply", len(preview))
		}
	}
}
func (r *acpReplay) Notify(method string, _ any) error {
	if method == "session/cancel" && r.promptGate != nil && !r.ignoreCancel {
		close(r.promptGate)
	}
	return nil
}
func (r *acpReplay) Handle(_ string, h func(rpc.Message)) { r.handler = h }
func (r *acpReplay) Done() <-chan struct{}                { return r.done }
func (r *acpReplay) Close() error                         { r.closed = true; return nil }

// OpenClaw ends a turn as cancelled when the model answers with its silent marker NO_REPLY.
func TestACPCancelledWithoutAStopRequestIsAnOrdinaryEnd(t *testing.T) {
	sessions, _ := savedSessions(t)
	r := &acpReplay{stopReason: "cancelled"}
	a := &ACP{Options: Options{Agent: config.Agent{Runtime: "dsh"}, Sessions: sessions}, client: r}
	session, err := a.OpenSession(context.Background(), "context", "full")
	if err != nil {
		t.Fatal(err)
	}
	out, err := session.Run(context.Background(), driver.Input{Message: "nothing to say"}, make(chan driver.Event, 8))
	if err != nil || out.Cancelled || out.Text != "" {
		t.Fatal("an unrequested cancelled stop must end the turn without text", out, err)
	}
}

// The process also runs the Agent's other sessions: a stop never ends it, even when the runtime
// leaves a tool running or does not confirm the stop at all.
func TestACPStopLeavesTheSharedProcessRunning(t *testing.T) {
	defer func(wait time.Duration) { stopConfirmWait = wait }(stopConfirmWait)
	stopConfirmWait = 20 * time.Millisecond
	for _, c := range []struct{ runningTool, ignoreCancel bool }{{false, false}, {true, false}, {false, true}} {
		sessions, _ := savedSessions(t)
		r := &acpReplay{
			done: make(chan struct{}), runningTool: c.runningTool, ignoreCancel: c.ignoreCancel,
			promptStarted: make(chan struct{}), promptGate: make(chan struct{}),
		}
		a := &ACP{Options: Options{Agent: config.Agent{Runtime: "dsh"}, Sessions: sessions}, client: r}
		session, err := a.OpenSession(context.Background(), "context", "full")
		if err != nil {
			t.Fatal(err)
		}
		ctx, cancel := context.WithCancel(context.Background())
		go func() { <-r.promptStarted; cancel() }()
		_, err = session.Run(ctx, driver.Input{Message: "loop"}, make(chan driver.Event, 8))
		if !errors.Is(err, context.Canceled) || errors.Is(err, driver.ErrStopUnconfirmed) != c.ignoreCancel {
			t.Fatal("the turn was not stopped", err)
		}
		if r.closed {
			t.Fatal("a stop ended the process that the Agent's other sessions share", c)
		}
	}
}

func TestACPDiscardStartsANewSessionAndKeepsOthers(t *testing.T) {
	sessions, _ := savedSessions(t)
	for _, key := range []string{"stopped", "other"} {
		if err := sessions.Put(key, store.Mapping{ID: key + "-session"}); err != nil {
			t.Fatal(err)
		}
	}
	r := &acpReplay{}
	a := &ACP{Options: Options{Agent: config.Agent{Runtime: "dsh"}, Sessions: sessions}, client: r, resume: true}
	if err := a.Discard("stopped"); err != nil {
		t.Fatal(err)
	}
	if _, err := a.OpenSession(context.Background(), "stopped", "full"); err != nil {
		t.Fatal(err)
	}
	if _, err := a.OpenSession(context.Background(), "other", "full"); err != nil {
		t.Fatal(err)
	}
	if strings.Join(r.methods, ",") != "session/new,session/resume" || r.closed {
		t.Fatal("a discarded session must be new and the others resumed in the same process", r.methods, r.closed)
	}
}

func TestDSHModesUseSeparateWorkersAndNewSessions(t *testing.T) {
	sessions, _ := savedSessions(t)
	original := store.Mapping{ID: "old-session"}
	if err := sessions.Put("context", original); err != nil {
		t.Fatal(err)
	}
	full, restricted := &acpReplay{}, &acpReplay{}
	d := &acpByMode{Options: Options{Agent: config.Agent{Runtime: "dsh"}, Sessions: sessions}}
	d.workers = map[string]*ACP{
		"full":       {Options: d.Options, client: full, resume: true},
		"restricted": {Options: d.Options, client: restricted, resume: true},
	}
	for _, mode := range []string{"full", "restricted"} {
		session, err := d.OpenSession(context.Background(), "context", mode)
		if err != nil {
			t.Fatal(err)
		}
		input := "## History\nEarlier messages\n## Current message\nTask"
		if _, err = session.Run(context.Background(), driver.Input{Message: input}, make(chan driver.Event, 8)); err != nil {
			t.Fatal(err)
		}
	}
	if len(full.methods) == 0 || full.methods[len(full.methods)-1] != "session/prompt" ||
		len(restricted.methods) == 0 || restricted.methods[len(restricted.methods)-1] != "session/prompt" {
		t.Fatal("each mode must run in its own worker", full.methods, restricted.methods)
	}
	if err := d.Stop(context.Background()); err != nil || !full.closed || !restricted.closed {
		t.Fatal("both policy workers must stop", err)
	}
}

func TestDSHFailedSessionOpenPreservesMapping(t *testing.T) {
	// A runtime rejection also tries a new session; a login requirement stops at once. No failure
	// may replace the mapping.
	for failure, calls := range map[error]int{
		errors.New("temporary failure"):                              1,
		&rpc.Error{Code: -32603, Message: "backend unavailable"}:     2,
		&rpc.Error{Code: -32000, Message: "Authentication required"}: 1,
	} {
		sessions, _ := savedSessions(t)
		before, _ := sessions.Get("context")
		r := &acpReplay{fail: failure}
		a := &ACP{Options: Options{Agent: config.Agent{Runtime: "dsh"}, Sessions: sessions}, client: r, resume: true}
		if _, err := a.OpenSession(context.Background(), "context", "restricted"); err == nil {
			t.Fatal("failed creation accepted")
		}
		after, _ := sessions.Get("context")
		if after != before || len(r.methods) != calls {
			t.Fatal(after, r.methods)
		}
	}
}

func TestACPRejectedRestoreStartsNewSession(t *testing.T) {
	sessions, _ := savedSessions(t)
	rejected := &rpc.Error{Code: -32603, Message: "session file is corrupted"}
	r := &acpReplay{refuse: map[string]error{"session/resume": rejected, "session/load": rejected}}
	a := &ACP{Options: Options{Agent: config.Agent{Runtime: "dsh"}, Sessions: sessions}, client: r, resume: true, load: true}
	if _, err := a.OpenSession(context.Background(), "context", "full"); err != nil {
		t.Fatal(err)
	}
	if strings.Join(r.methods, ",") != "session/resume,session/load,session/new" {
		t.Fatal(r.methods)
	}
	if m, _ := sessions.Get("context"); m.ID != "new-session" {
		t.Fatal("mapping was not moved to the new session", m)
	}
}

func TestACPSendsHistoryOnlyToANewSession(t *testing.T) {
	sessions, _ := savedSessions(t)
	r := &acpReplay{}
	a := &ACP{Options: Options{Agent: config.Agent{Runtime: "dsh"}, Sessions: sessions}, client: r, resume: true}
	input := driver.Input{Message: "Task", MessageWithHistory: "History\nTask"}
	for _, key := range []string{"context", "fresh", "fresh"} {
		session, err := a.OpenSession(context.Background(), key, "full")
		if err != nil {
			t.Fatal(err)
		}
		if _, err = session.Run(context.Background(), input, make(chan driver.Event, 8)); err != nil {
			t.Fatal(err)
		}
	}
	if strings.Join(r.inputs, "|") != "Task|History\nTask|Task" {
		t.Fatal("only the first input of a new session carries the history", r.inputs)
	}
}

func TestDSHPrivatePatchesPinSandboxAndKeepDefaultSkillRoots(t *testing.T) {
	root := t.TempDir()
	for _, mode := range []string{"full", "restricted"} {
		args, cleanup, err := dshLaunch(mode, root)
		if err != nil {
			t.Fatal(err)
		}
		path := args[len(args)-1]
		data, err := os.ReadFile(path)
		if err != nil {
			t.Fatal(err)
		}
		var patches []struct {
			ID     string
			Config map[string]any
		}
		if err = json.Unmarshal(data, &patches); err != nil {
			t.Fatal(err)
		}
		want := "read-only"
		if mode == "full" {
			want = "danger-full-access"
		}
		if patches[0].Config["mode"] != want || patches[0].Config["workspaceRoot"] != root || len(patches) != 2 {
			t.Fatal("the patch must leave DSH's own skill roots untouched", patches)
		}
		cleanup()
		if _, err = os.Stat(path); !os.IsNotExist(err) {
			t.Fatal("temporary policy not cleaned")
		}
	}
}
