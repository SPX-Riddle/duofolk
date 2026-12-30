package native

import (
	"context"
	"encoding/json"
	"errors"
	"strings"
	"testing"
	"time"

	"github.com/SPX-Riddle/duofolk/connector/internal/config"
	"github.com/SPX-Riddle/duofolk/connector/internal/driver"
	"github.com/SPX-Riddle/duofolk/connector/internal/rpc"
	"github.com/SPX-Riddle/duofolk/connector/internal/store"
)

type branchRPC struct {
	codexReplay
	occupied, ignoreBoundary, rejectCached bool
	pinned                                 string
}

func (r *branchRPC) Call(ctx context.Context, method string, params, response any) error {
	switch method {
	case "turn/start":
		if r.rejectCached {
			r.rejectCached = false
			return &rpc.Error{Code: -32600, Message: "thread not found: original-thread"}
		}
	case "thread/resume", "thread/fork":
		r.methods = append(r.methods, method)
		if method == "thread/resume" && r.occupied {
			return &rpc.Error{Code: -32600, Message: "thread original-thread already has an active writer"}
		}
		id := "original-thread"
		turns := []map[string]string{{"id": "checkpoint", "status": "completed"}}
		if method == "thread/fork" {
			id = "branch"
			r.pinned, _ = params.(map[string]any)["lastTurnId"].(string)
		}
		if method == "thread/resume" || r.ignoreBoundary {
			turns = append(turns, map[string]string{"id": "external", "status": "completed"})
		}
		data, _ := json.Marshal(map[string]any{"thread": map[string]any{"id": id, "turns": turns}})
		return json.Unmarshal(data, response)
	case "thread/unsubscribe":
		r.methods = append(r.methods, method)
		return nil
	}
	return r.codexReplay.Call(ctx, method, params, response)
}

func TestCodexRecoversOnlyTrustedHistory(t *testing.T) {
	for _, tc := range []struct {
		name                          string
		occupied, legacy, ignore, hot bool
	}{
		{name: "writer", occupied: true},
		{name: "released"},
		{name: "old runtime ignored boundary", ignore: true},
		{name: "old mapping", legacy: true},
		{name: "unloaded", hot: true, occupied: true},
	} {
		t.Run(tc.name, func(t *testing.T) {
			sessions, path := savedSessions(t)
			m := store.Mapping{ID: "original-thread"}
			if !tc.legacy {
				m.LastTurnID = "checkpoint"
			}
			if err := sessions.Put("context", m); err != nil {
				t.Fatal(err)
			}
			r := &branchRPC{occupied: tc.occupied, ignoreBoundary: tc.ignore, rejectCached: tc.hot}
			c := &Codex{Options: Options{Sessions: sessions}, client: r}
			if tc.hot {
				c.live = map[string]*codexSession{"context": {owner: c, client: r, options: c.Options, key: "context", mode: "full", id: m.ID, mapping: m, started: true, denied: make(chan struct{}, 1)}}
			}
			session, err := c.OpenSession(t.Context(), "context", "full")
			if err != nil {
				t.Fatal(err)
			}
			_, err = session.Run(t.Context(), driver.Input{Message: "current", MessageWithHistory: "history"}, make(chan driver.Event, 8))
			if err != nil {
				t.Fatal(err)
			}
			reloaded, err := store.OpenSessions(path)
			if err != nil {
				t.Fatal(err)
			}
			saved, _ := reloaded.Get("context")
			id, input := "branch", "current"
			if tc.ignore || tc.legacy {
				id, input = "new-thread", "history"
			}
			if saved.ID != id || saved.LastTurnID != "turn-1" || r.pinned != m.LastTurnID || len(r.inputs) != 1 || r.inputs[0] != input {
				t.Fatal(saved, r.pinned, r.inputs)
			}
			if tc.occupied && strings.Contains(strings.Join(r.methods, ","), "unsubscribe") {
				t.Fatal("released another writer")
			}
		})
	}
}

func TestCodexNoReplayOnUnknownStart(t *testing.T) {
	sessions, _ := savedSessions(t)
	r := &codexReplay{startError: errors.New("thread not found: original-thread")}
	c := &Codex{Options: Options{Sessions: sessions}, client: r}
	session, err := c.OpenSession(t.Context(), "context", "full")
	if err != nil {
		t.Fatal(err)
	}
	if _, err = session.Run(t.Context(), driver.Input{Message: "once"}, make(chan driver.Event, 8)); err == nil || len(r.inputs) != 1 {
		t.Fatal(err, r.inputs)
	}
}

func TestOldCheckpointCannotReplaceNewSession(t *testing.T) {
	sessions, _ := savedSessions(t)
	old, _ := sessions.Get("context")
	g := sessions.Generation("context")
	if err := sessions.Put("context", store.Mapping{ID: "new"}); err != nil {
		t.Fatal(err)
	}
	if ok, err := sessions.ReplaceIf("context", old, store.Mapping{ID: "old"}, g); err != nil || ok {
		t.Fatal(ok, err)
	}
	if err := sessions.Delete("context"); err != nil {
		t.Fatal(err)
	}
	if err := sessions.Put("context", old); err != nil {
		t.Fatal(err)
	}
	if ok, err := sessions.ReplaceIf("context", old, store.Mapping{ID: "old"}, g); err != nil || ok {
		t.Fatal(ok, err)
	}
}

type leaseRPC struct {
	acpReplay
	reject  []string
	blocked chan struct{}
}

func (r *leaseRPC) Call(ctx context.Context, method string, params, response any) error {
	switch method {
	case "session/prompt":
		if len(r.reject) > 0 {
			code := r.reject[0]
			r.reject = r.reject[1:]
			r.methods = append(r.methods, method)
			return &rpc.Error{Code: -32600, Data: json.RawMessage(`{"code":"` + code + `"}`)}
		}
	case "session/close":
		r.methods = append(r.methods, method)
		return nil
	case "session/resume":
		r.methods = append(r.methods, method)
		return json.Unmarshal([]byte(`{"modes":{"availableModes":[{"id":"plan"}]}}`), response)
	case "session/set_mode":
		if r.blocked != nil {
			close(r.blocked)
			<-ctx.Done()
			return ctx.Err()
		}
	}
	return r.acpReplay.Call(ctx, method, params, response)
}

func kimiFixture(t *testing.T, r *leaseRPC) (*ACP, driver.Session) {
	t.Helper()
	sessions, _ := savedSessions(t)
	a := &ACP{Options: Options{Sessions: sessions, Agent: config.Agent{Runtime: "kimi"}}, client: r, resume: true}
	session, err := a.OpenSession(t.Context(), "context", "restricted")
	if err != nil {
		t.Fatal(err)
	}
	return a, session
}

func TestKimiRecovery(t *testing.T) {
	withBusyRetryWait(t, time.Millisecond)
	for _, tc := range []struct {
		name    string
		rejects []string
		want    string
	}{
		{"release", []string{"session.occupied"}, "session/prompt,session/prompt"},
		{"stale", []string{"session.stale"}, "session/prompt,session/close,session/resume,session/set_mode,session/prompt"},
		{"busy", []string{"session.occupied", "session.occupied", "session.occupied"}, "session/prompt,session/prompt,session/prompt,session/new,session/set_mode,session/prompt"},
	} {
		t.Run(tc.name, func(t *testing.T) {
			r := &leaseRPC{reject: tc.rejects}
			r.session = map[string]any{"sessionId": "new", "modes": map[string]any{"availableModes": []map[string]string{{"id": "plan"}}}}
			a, s := kimiFixture(t, r)
			r.methods = nil
			_, err := s.Run(t.Context(), driver.Input{Message: "task", MessageWithHistory: "history"}, make(chan driver.Event, 8))
			if err != nil || strings.Join(r.methods, ",") != tc.want || len(r.inputs) != 1 {
				t.Fatal(err, r.methods, r.inputs)
			}
			m, _ := a.Sessions.Get("context")
			if tc.name == "busy" && (r.inputs[0] != "history" || m.ID != "new") {
				t.Fatal(m, r.inputs)
			}
		})
	}
}

func TestKimiCancelDuringReopenInvalidatesHandle(t *testing.T) {
	r := &leaseRPC{reject: []string{"session.stale"}}
	a, s := kimiFixture(t, r)
	r.blocked = make(chan struct{})
	done := make(chan bool, 1)
	go func() {
		out, err := s.Run(t.Context(), driver.Input{Message: "task"}, make(chan driver.Event, 8))
		done <- out.Cancelled && err == nil
	}()
	select {
	case <-r.blocked:
	case <-time.After(time.Second):
		t.Fatal("mode not reapplied")
	}
	if err := s.Cancel(t.Context()); err != nil {
		t.Fatal(err)
	}
	if !<-done || len(r.inputs) > 0 {
		t.Fatal("cancelled task ran")
	}
	r.blocked = nil
	r.methods = nil
	next, err := a.OpenSession(t.Context(), "context", "restricted")
	if err != nil || next == s || strings.Join(r.methods, ",") != "session/resume,session/set_mode" {
		t.Fatal(err, r.methods)
	}
}

func TestACPWaitsOnlyForKnownWriterConflicts(t *testing.T) {
	withBusyRetryWait(t, time.Millisecond)
	for _, tt := range []struct {
		profile string
		resume  bool
		failure *rpc.Error
		calls   int
	}{
		{"dsh", true, &rpc.Error{Code: -32603, Data: json.RawMessage(`{"details":"session x already owned by an active write handle"}`)}, 3},
		{"vibe", false, &rpc.Error{Code: -31002, Message: "Session is already open: x"}, 3},
		{"kimi", true, &rpc.Error{Code: -32603, Data: json.RawMessage(`{"details":"This session is in use by another Kimi Code CLI instance."}`)}, 3},
		{"qwen", true, &rpc.Error{Code: -31002, Message: "Session is already open: x"}, 1},
	} {
		method := "session/load"
		if tt.resume {
			method = "session/resume"
		}
		r := &acpReplay{refuse: map[string]error{method: tt.failure}}
		var raw json.RawMessage
		err := restoreACP(t.Context(), Options{}, acpStarted{client: r, load: !tt.resume, resume: tt.resume}, acpProfile{ID: tt.profile}, map[string]any{"sessionId": "x"}, &raw)
		if !errors.Is(err, tt.failure) || len(r.methods) != tt.calls {
			t.Fatal(tt.profile, r.methods, err)
		}
	}
}

func TestKimiNeverRetriesAfterToolActivity(t *testing.T) {
	r := &leaseRPC{}
	a, s := kimiFixture(t, r)
	r.runningTool = true
	r.promptErr = &rpc.Error{Code: -32600, Data: json.RawMessage(`{"code":"session.stale"}`)}
	r.methods = nil
	_, err := s.Run(t.Context(), driver.Input{Message: "task"}, make(chan driver.Event, 8))
	if !errors.Is(err, r.promptErr) || len(r.methods) != 1 || len(r.inputs) != 1 || a.live["context"] != nil {
		t.Fatal(err, r.methods, r.inputs)
	}
}
