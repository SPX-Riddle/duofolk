package native

import (
	"context"
	"encoding/json"
	"errors"
	"os"
	"strings"
	"testing"

	"github.com/SPX-Riddle/duofolk/connector/internal/config"
	"github.com/SPX-Riddle/duofolk/connector/internal/driver"
	"github.com/SPX-Riddle/duofolk/connector/internal/rpc"
)

// withProfile puts a test-only profile first in the table for the duration of the test.
func withProfile(t *testing.T, p acpProfile) {
	t.Helper()
	original := acpProfiles
	acpProfiles = append([]acpProfile{p}, acpProfiles...)
	t.Cleanup(func() { acpProfiles = original })
}

func TestACPAuthenticatesOnlyWithADeclaredMethod(t *testing.T) {
	stubProbes(t)
	exe, err := os.Executable()
	if err != nil {
		t.Fatal(err)
	}
	for _, c := range []struct {
		auth     string
		loggedIn bool
	}{{"", true}, {"other_login", true}, {"fixture_login", false}} {
		withProfile(t, acpProfile{ID: "fixture", Args: []string{"-test.run=^TestRuntimeFixtureProcess$"}, Auth: c.auth})
		sessions, _ := savedSessions(t)
		a := &ACP{Options: Options{
			Agent:       config.Agent{Runtime: "fixture", Executable: exe, Workdir: t.TempDir()},
			Environment: append(os.Environ(), "DUOFOLK_RUNTIME_FIXTURE=1", "DUOFOLK_FIXTURE_AUTH=required"),
			Sessions:    sessions,
		}}
		_, err = a.Start(context.Background())
		_ = a.Stop(context.Background())
		if (err == nil) != c.loggedIn || !c.loggedIn && !notLoggedIn(err) {
			t.Fatal(c.auth, err)
		}
	}
}

func TestACPAuthRequiredFailsTheTurnAndTheNextStartChecksAgain(t *testing.T) {
	authRequired := &rpc.Error{Code: -32000, Message: "Authentication required"}
	t.Run("prompt", func(t *testing.T) {
		probes := stubFailingProbe(t)
		sessions, _ := savedSessions(t)
		r := &acpReplay{done: make(chan struct{}), promptErr: authRequired}
		a := &ACP{Options: Options{Agent: config.Agent{Runtime: "opencode"}, Sessions: sessions}, client: r}
		r.session = map[string]any{"sessionId": "new-session", "configOptions": []any{
			map[string]any{"id": "mode", "options": []any{map[string]any{"value": "build"}}},
		}}
		s, err := a.OpenSession(context.Background(), "context", "full")
		if err != nil {
			t.Fatal(err)
		}
		if _, err = s.Run(context.Background(), driver.Input{Message: "task"}, make(chan driver.Event, 8)); !notLoggedIn(err) {
			t.Fatal("authRequired was not reported as a missing login", err)
		}
		if _, err = a.Start(context.Background()); !errors.Is(err, errRelaunch) || !r.closed || probes.Load() != 1 {
			t.Fatal("the next Start must check the runtime again", err, r.closed, probes.Load())
		}
	})
	t.Run("session", func(t *testing.T) {
		stubFailingProbe(t)
		sessions, _ := savedSessions(t)
		r := &acpReplay{done: make(chan struct{}), refuse: map[string]error{"session/new": authRequired}}
		a := &ACP{Options: Options{Agent: config.Agent{Runtime: "dsh"}, Sessions: sessions}, client: r}
		if _, err := a.OpenSession(context.Background(), "context", "full"); !notLoggedIn(err) {
			t.Fatal(err)
		}
		if _, err := a.Start(context.Background()); !errors.Is(err, errRelaunch) {
			t.Fatal("a cached Start survived a missing login", err)
		}
	})
}

type recordedReply struct {
	method string
	result any
	err    *rpc.Error
}
type responder struct{ replies []recordedReply }

func (r *responder) Respond(request rpc.Message, result any, failure *rpc.Error) error {
	r.replies = append(r.replies, recordedReply{request.Method, result, failure})
	return nil
}
func (r *responder) Notify(string, any) error { return nil }

func TestACPAnswersExtensionRequestsFromTheProfile(t *testing.T) {
	// Shaped like Cursor's blocking requests, with a reply that depends on the run mode.
	profile := acpProfile{ID: "fixture", Requests: map[string]acpReply{
		"cursor/ask_question": {Result: map[string]any{"outcome": map[string]string{"outcome": "skipped"}}},
		"cursor/create_plan": {ByMode: map[string]any{
			"full":       map[string]any{"outcome": map[string]string{"outcome": "accepted"}},
			"restricted": map[string]any{"outcome": map[string]string{"outcome": "rejected"}},
		}},
	}}
	var log strings.Builder
	a := &ACP{Options: Options{Stderr: &log}}
	for _, mode := range []string{"full", "restricted"} {
		a.sessions.Store(mode+"-session", &acpSession{mode: mode})
	}
	request := func(method, session string) rpc.Message {
		params, _ := json.Marshal(map[string]string{"sessionId": session})
		return rpc.Message{ID: json.RawMessage(`1`), Method: method, Params: params}
	}
	r := &responder{}
	for _, m := range []rpc.Message{
		request("cursor/ask_question", "full-session"),
		request("cursor/create_plan", "full-session"),
		request("cursor/create_plan", "restricted-session"),
		request("fs/read_text_file", "full-session"),
		request("vendor/unknown", "full-session"),
	} {
		a.request(r, profile, m)
	}
	outcome := func(i int) string {
		b, _ := json.Marshal(r.replies[i].result)
		return string(b)
	}
	if outcome(0) != `{"outcome":{"outcome":"skipped"}}` || outcome(1) != `{"outcome":{"outcome":"accepted"}}` ||
		outcome(2) != `{"outcome":{"outcome":"rejected"}}` {
		t.Fatal("fixed replies", outcome(0), outcome(1), outcome(2))
	}
	if r.replies[3].err == nil || r.replies[3].err.Code != -32601 || r.replies[4].err == nil || r.replies[4].err.Code != -32601 {
		t.Fatal("unsupported requests must be refused", r.replies[3:])
	}
	if !strings.Contains(log.String(), `"vendor/unknown"`) || strings.Contains(log.String(), "fs/") {
		t.Fatal("only unknown extension requests are logged", log.String())
	}
}

func TestACPModelFallsBackToCurrentModelIDAndImagesFollowTheProfile(t *testing.T) {
	for runtime, images := range map[string]bool{"opencode": true, "dsh": false} {
		sessions, _ := savedSessions(t)
		r := &acpReplay{session: map[string]any{
			"sessionId": "new-session",
			"models":    map[string]any{"currentModelId": "fixture-model"},
			"configOptions": []any{
				map[string]any{"id": "mode", "options": []any{map[string]any{"value": "build"}}},
			},
		}}
		a := &ACP{Options: Options{Agent: config.Agent{Runtime: runtime}, Sessions: sessions}, client: r, images: true}
		s, err := a.OpenSession(context.Background(), "context", "full")
		if err != nil {
			t.Fatal(err)
		}
		session := s.(*acpSession)
		if session.model != "fixture-model" || session.images != images {
			t.Fatal(runtime, session.model, session.images)
		}
	}
}
