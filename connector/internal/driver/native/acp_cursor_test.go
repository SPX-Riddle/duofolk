package native

import (
	"context"
	"encoding/json"
	"strings"
	"testing"

	"github.com/SPX-Riddle/duofolk/connector/internal/config"
	"github.com/SPX-Riddle/duofolk/connector/internal/rpc"
)

func TestCursorRunsOnlyFullSessionsInAgentMode(t *testing.T) {
	sessions, _ := savedSessions(t)
	r := &acpReplay{session: map[string]any{
		"sessionId": "new-session",
		"modes": map[string]any{"availableModes": []any{
			map[string]any{"id": "agent"}, map[string]any{"id": "plan"}, map[string]any{"id": "ask"},
		}},
	}}
	a := &ACP{Options: Options{Agent: config.Agent{Runtime: "cursor"}, Sessions: sessions}, client: r}
	if _, err := a.OpenSession(context.Background(), "restricted", "restricted"); !unsupported(err) || len(r.methods) != 0 {
		t.Fatal("cursor restricted must fail before any request", err, r.methods)
	}
	if _, err := a.OpenSession(context.Background(), "full", "full"); err != nil ||
		strings.Join(r.methods, ",") != "session/new,session/set_mode" || r.params[1].(map[string]string)["modeId"] != "agent" {
		t.Fatal(err, r.methods, r.params)
	}
}

func TestCursorExtensionRequestsGetTheirFixedReplies(t *testing.T) {
	profile, _ := lookupProfile("cursor")
	if profile.Auth != "" {
		t.Fatal("authenticate would start a browser login when Cursor is logged out")
	}
	var log strings.Builder
	a := &ACP{Options: Options{Stderr: &log}}
	a.sessions.Store("session", &acpSession{mode: "full"})
	params, _ := json.Marshal(map[string]string{"sessionId": "session"})
	r := &responder{}
	methods := []string{"cursor/ask_question", "cursor/create_plan", "cursor/update_todos", "cursor/task", "cursor/generate_image"}
	for _, method := range methods {
		a.request(r, profile, rpc.Message{ID: json.RawMessage(`1`), Method: method, Params: params})
	}
	replies := make([]string, len(r.replies))
	for i, reply := range r.replies {
		if reply.err != nil {
			t.Fatal(methods[i], reply.err)
		}
		b, _ := json.Marshal(reply.result)
		replies[i] = string(b)
	}
	if strings.Join(replies, " ") != `{"outcome":{"outcome":"skipped"}} {"outcome":{"outcome":"accepted"}} {} {} {}` || log.Len() != 0 {
		t.Fatal(replies, log.String())
	}
}
