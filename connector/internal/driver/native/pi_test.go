package native

import (
	"bufio"
	"context"
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"testing"
	"time"

	"github.com/SPX-Riddle/duofolk/connector/internal/config"
	"github.com/SPX-Riddle/duofolk/connector/internal/driver"
	"github.com/SPX-Riddle/duofolk/connector/internal/store"
)

// Dispatch before Go's test flag parsing so the subprocess accepts Pi's CLI.
func TestMain(m *testing.M) {
	if os.Getenv("DUOFOLK_PI_SESSION_FIXTURE") == "1" {
		piSessionFixture()
		os.Exit(0)
	}
	if os.Getenv("DUOFOLK_VERSION_FIXTURE") != "" {
		versionFixture()
	}
	if os.Getenv("DUOFOLK_CLAUDE_AUTH_FIXTURE") != "" {
		claudeAuthFixture()
	}
	os.Exit(m.Run())
}

func piSessionFixture() {
	id, behavior := "", os.Getenv("DUOFOLK_PI_FIXTURE_BEHAVIOR")
	if len(os.Args) > 2 && os.Args[1] == "auth" && os.Args[2] == "check" {
		_, _ = os.Stdout.WriteString(`{"status":"ready"}` + "\n")
		return
	}
	for i := 1; i+1 < len(os.Args); i++ {
		switch os.Args[i] {
		case "--session-id":
			id = os.Args[i+1]
		case "--append-system-prompt":
			// The platform message carries the rules; a system prompt is never added.
			return
		}
	}
	if behavior == "exit-before-ready" {
		return
	}
	scanner := bufio.NewScanner(os.Stdin)
	writer := json.NewEncoder(os.Stdout)
	for scanner.Scan() {
		var request struct{ Type, ID, Message string }
		_ = json.Unmarshal(scanner.Bytes(), &request)
		switch request.Type {
		case "get_state":
			if behavior == "wait-until-cancelled" {
				continue
			}
			// Readiness waits until the test creates the gate file, so the open succeeds late.
			for gate := os.Getenv("DUOFOLK_PI_READY_GATE"); gate != ""; time.Sleep(5 * time.Millisecond) {
				if _, err := os.Stat(gate); err == nil {
					break
				}
			}
			// An unrelated response must not be mistaken for readiness.
			_ = writer.Encode(map[string]any{"type": "response", "id": "unrelated", "command": "get_state", "success": false})
			stateID := id
			if behavior == "wrong-session" {
				stateID = "different-session"
			}
			// The model is what the login check looks for; a logged-out pi reports none.
			state := map[string]any{"sessionId": stateID, "model": map[string]string{"id": "fixture-model", "provider": "fixture"}}
			if behavior == "logged-out" {
				delete(state, "model")
			}
			_ = writer.Encode(map[string]any{"type": "response", "id": request.ID, "command": "get_state",
				"success": behavior != "reject-ready", "data": state})
		case "prompt":
			if request.Message == "hold" {
				continue // the turn runs until abort
			}
			_ = writer.Encode(map[string]any{"type": "message_end", "message": map[string]any{
				"role": "assistant", "content": []map[string]string{{"type": "text", "text": request.Message}},
			}})
			_ = writer.Encode(map[string]string{"type": "agent_settled"})
		case "abort":
			_ = writer.Encode(map[string]any{"type": "message_end", "message": map[string]any{"role": "assistant", "stopReason": "aborted"}})
			_ = writer.Encode(map[string]string{"type": "agent_settled"})
		}
	}
}

func piTestDriver(t *testing.T) (*Pi, string) {
	t.Helper()
	root := t.TempDir()
	path := filepath.Join(root, "mappings", "sessions.json")
	sessions, err := store.OpenSessions(path)
	if err != nil {
		t.Fatal(err)
	}
	exe, err := os.Executable()
	if err != nil {
		t.Fatal(err)
	}
	p := &Pi{Options: Options{Agent: config.Agent{Executable: exe, Workdir: root},
		Environment: append(os.Environ(), "DUOFOLK_PI_SESSION_FIXTURE=1"), Sessions: sessions}}
	t.Cleanup(func() { _ = p.Stop(context.Background()) })
	return p, path
}

func openPiTestSession(t *testing.T, p *Pi, key, mode string) *piSession {
	t.Helper()
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	s, err := p.OpenSession(ctx, key, mode)
	if err != nil {
		t.Fatal(err)
	}
	return s.(*piSession)
}

func TestPiSessionsPersistAndOnlyANewOneReceivesHistory(t *testing.T) {
	p, path := piTestDriver(t)
	session := openPiTestSession(t, p, "context", "full")
	other := openPiTestSession(t, p, "other-context", "full")
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	input := driver.Input{Message: "Task", MessageWithHistory: "History\nTask"}
	for _, want := range []string{input.MessageWithHistory, input.Message} {
		out, err := session.Run(ctx, input, make(chan driver.Event, 8))
		if err != nil || out.Text != want {
			t.Fatal("only the first input of a new session carries the history", out, err)
		}
	}
	if openPiTestSession(t, p, "context", "full") != session {
		t.Fatal("the live session was not reused")
	}
	if openPiTestSession(t, p, "other-context", "full") != other {
		t.Fatal("another context was changed")
	}
	if err := p.Stop(ctx); err != nil {
		t.Fatal(err)
	}
	var err error
	p.Sessions, err = store.OpenSessions(path)
	if err != nil {
		t.Fatal(err)
	}
	resumed := openPiTestSession(t, p, "context", "full")
	if resumed.id != session.id {
		t.Fatal("restart did not restore the persisted session")
	}
	if out, err := resumed.Run(ctx, input, make(chan driver.Event, 8)); err != nil || out.Text != input.Message {
		t.Fatal("a restored session received the history again", out, err)
	}
	// A mode-only transition changes tools but does not discard native history.
	restricted := openPiTestSession(t, p, "context", "restricted")
	if restricted.id != session.id || restricted == resumed {
		t.Fatal("mode change did not restart with the same native session")
	}
	mapping, ok := p.Sessions.Get("context")
	if !ok || mapping.ID != session.id {
		t.Fatal("mapping not persisted under the platform context")
	}
}

func TestPiFailedSessionInitializationPreservesMapping(t *testing.T) {
	for _, behavior := range []string{"exit-before-ready", "reject-ready", "wrong-session", "wait-until-cancelled"} {
		t.Run(behavior, func(t *testing.T) {
			p, path := piTestDriver(t)
			openPiTestSession(t, p, "context", "full")
			before, _ := p.Sessions.Get("context")
			if err := p.Stop(context.Background()); err != nil {
				t.Fatal(err)
			}
			environment := p.Environment
			p.Environment = append(append([]string{}, environment...), "DUOFOLK_PI_FIXTURE_BEHAVIOR="+behavior)
			ctx, cancel := context.WithTimeout(context.Background(), 200*time.Millisecond)
			defer cancel()
			if _, err := p.OpenSession(ctx, "context", "full"); err == nil {
				t.Fatal("uninitialized session was accepted")
			}
			disk, err := store.OpenSessions(path)
			if err != nil {
				t.Fatal(err)
			}
			after, _ := disk.Get("context")
			memory, _ := p.Sessions.Get("context")
			if after != before || memory != before {
				t.Fatal("failed initialization replaced the persisted mapping")
			}
			p.Environment = environment
			retry := openPiTestSession(t, p, "context", "full")
			if retry.id != before.ID {
				t.Fatal("retry did not restore the preserved session")
			}
		})
	}
}

func TestPiFailedMappingWritePreservesPreviousSession(t *testing.T) {
	p, path := piTestDriver(t)
	openPiTestSession(t, p, "context", "full")
	before, _ := p.Sessions.Get("context")
	if err := p.Stop(context.Background()); err != nil {
		t.Fatal(err)
	}
	dir := filepath.Dir(path)
	if err := os.Rename(dir, dir+".saved"); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(dir, []byte("block mapping directory"), 0600); err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	if _, err := p.OpenSession(ctx, "context", "full"); err == nil {
		t.Fatal("failed mapping write was accepted")
	}
	after, _ := p.Sessions.Get("context")
	if after != before {
		t.Fatal("failed mapping write replaced the in-memory mapping")
	}
	if err := os.Remove(dir); err != nil {
		t.Fatal(err)
	}
	if err := os.Rename(dir+".saved", dir); err != nil {
		t.Fatal(err)
	}
	retry := openPiTestSession(t, p, "context", "full")
	if retry.id != before.ID {
		t.Fatal("retry did not restore the previous session after a failed write")
	}
}

// A stop goes through pi's own abort, which ends the turn's commands; the process stays for the
// session's next turn.
func TestPiStopAbortsTheTurnAndKeepsTheProcess(t *testing.T) {
	p, _ := piTestDriver(t)
	s := openPiTestSession(t, p, "context", "full")
	ctx, cancel := context.WithCancel(context.Background())
	go func() { time.Sleep(100 * time.Millisecond); cancel() }()
	if _, err := s.Run(ctx, driver.Input{Message: "hold"}, make(chan driver.Event, 8)); !errors.Is(err, context.Canceled) ||
		errors.Is(err, driver.ErrStopUnconfirmed) {
		t.Fatal("the abort was not confirmed", err)
	}
	out, err := s.Run(context.Background(), driver.Input{Message: "next"}, make(chan driver.Event, 8))
	if err != nil || out.Text != "next" {
		t.Fatal("the process did not survive the stop", out, err)
	}
}
