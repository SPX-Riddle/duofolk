package native

import (
	"context"
	"strings"
	"testing"

	"github.com/SPX-Riddle/duofolk/connector/internal/config"
)

func TestHermesRestrictedSessionsAreUnsupported(t *testing.T) {
	sessions, _ := savedSessions(t)
	r := &acpReplay{session: map[string]any{
		"sessionId": "new-session",
		"modes": map[string]any{"availableModes": []any{
			map[string]any{"id": "default"}, map[string]any{"id": "accept_edits"}, map[string]any{"id": "dont_ask"},
		}},
	}}
	a := &ACP{Options: Options{Agent: config.Agent{Runtime: "hermes"}, Sessions: sessions}, client: r}
	if _, err := a.OpenSession(context.Background(), "restricted", "restricted"); !unsupported(err) || len(r.methods) != 0 {
		t.Fatal("hermes restricted must fail before any request", err, r.methods)
	}
	if _, err := a.OpenSession(context.Background(), "full", "full"); err != nil ||
		strings.Join(r.methods, ",") != "session/new,session/set_mode" || r.params[1].(map[string]string)["modeId"] != "dont_ask" {
		t.Fatal(err, r.methods, r.params)
	}
}
