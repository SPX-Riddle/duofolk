package cli

import (
	"bufio"
	"context"
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"github.com/SPX-Riddle/duofolk/connector/internal/config"
	"github.com/SPX-Riddle/duofolk/connector/internal/driver"
	"github.com/SPX-Riddle/duofolk/connector/internal/driver/native"
	"github.com/SPX-Riddle/duofolk/connector/internal/runtime"
	"github.com/SPX-Riddle/duofolk/connector/internal/store"
)

// TestMain lets the test binary stand in for an ACP runtime before Go parses test flags.
func TestMain(m *testing.M) {
	if os.Getenv("DUOFOLK_ACP_FIXTURE") == "1" {
		acpFixture()
		os.Exit(0)
	}
	os.Exit(m.Run())
}

// acpFixture answers --version, the OpenClaw Gateway policy call and a minimal ACP session. It
// appends every ACP method and gateway call to DUOFOLK_ACP_FIXTURE_LOG, so a test can see what ran.
func acpFixture() {
	record := func(line string) {
		f, err := os.OpenFile(os.Getenv("DUOFOLK_ACP_FIXTURE_LOG"), os.O_CREATE|os.O_APPEND|os.O_WRONLY, 0600)
		if err == nil {
			_, _ = f.WriteString(line + "\n")
			_ = f.Close()
		}
	}
	args := os.Args[1:]
	switch {
	case len(args) > 0 && args[0] == "--version":
		_, _ = os.Stdout.WriteString("1.0.0\n")
		return
	case len(args) > 0 && args[0] == "gateway":
		record("gateway " + args[2])
		if os.Getenv("DUOFOLK_GATEWAY_FAIL") == "1" {
			os.Exit(1)
		}
		_, _ = os.Stdout.WriteString("{}\n")
		return
	}
	scanner := bufio.NewScanner(os.Stdin)
	writer := json.NewEncoder(os.Stdout)
	reply := func(id json.RawMessage, result any) {
		_ = writer.Encode(map[string]any{"jsonrpc": "2.0", "id": id, "result": result})
	}
	for scanner.Scan() {
		var request struct {
			ID     json.RawMessage `json:"id"`
			Method string          `json:"method"`
			Params struct {
				SessionID string `json:"sessionId"`
			} `json:"params"`
		}
		if json.Unmarshal(scanner.Bytes(), &request) != nil || request.Method == "" {
			continue
		}
		record(request.Method)
		switch request.Method {
		case "initialize":
			reply(request.ID, map[string]any{"protocolVersion": 1})
		case "session/new":
			reply(request.ID, map[string]any{"sessionId": "preflight", "configOptions": []any{
				map[string]any{"id": "elevated_level", "options": []any{map[string]string{"value": "off"}}},
			}})
		case "session/set_config_option", "session/set_mode":
			reply(request.ID, map[string]any{})
		case "session/prompt":
			_ = writer.Encode(map[string]any{"jsonrpc": "2.0", "method": "session/update", "params": map[string]any{
				"sessionId": request.Params.SessionID,
				"update":    map[string]any{"sessionUpdate": "agent_message_chunk", "messageId": "m1", "content": map[string]string{"type": "text", "text": "READY"}},
			}})
			reply(request.ID, map[string]any{"stopReason": "end_turn"})
		}
	}
}

// fixtureDriver is the real driver of runtime kind, started on the fixture runtime.
func fixtureDriver(t *testing.T, kind string, gatewayFails bool) (driver.Driver, func() []string) {
	t.Helper()
	exe, err := os.Executable()
	if err != nil {
		t.Fatal(err)
	}
	dir := t.TempDir()
	log := filepath.Join(dir, "calls.log")
	t.Setenv("DUOFOLK_ACP_FIXTURE", "1")
	t.Setenv("DUOFOLK_ACP_FIXTURE_LOG", log)
	if gatewayFails {
		t.Setenv("DUOFOLK_GATEWAY_FAIL", "1")
	}
	sessions, err := store.OpenSessions(filepath.Join(dir, "sessions.json"))
	if err != nil {
		t.Fatal(err)
	}
	d, err := runtime.New(native.Options{
		Agent:       config.Agent{ID: "1", Runtime: kind, Executable: exe, Workdir: dir},
		Environment: os.Environ(),
		Sessions:    sessions,
	})
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = d.Stop(context.Background()) })
	return d, func() []string {
		data, _ := os.ReadFile(log)
		return strings.Fields(strings.ReplaceAll(string(data), "gateway ", "gateway:"))
	}
}

// When OpenClaw supports restricted mode but its Gateway cannot apply the restricted policy, the
// check fails without a full-mode session and without running the model.
func TestPreflightFailsWhenTheRestrictedPolicyCannotBeApplied(t *testing.T) {
	d, calls := fixtureDriver(t, "openclaw", true)
	_, err := probeRuntime(context.Background(), d, "openclaw", true)
	if err == nil || errors.Is(err, driver.ErrModeUnsupported) {
		t.Fatal("the preflight must fail on the policy", err)
	}
	got := strings.Join(calls(), ",")
	if got != "initialize,gateway:sessions.create" {
		t.Fatal("the preflight opened a session or ran the model after the policy failed:", got)
	}
}

// With the policy applied, the same runtime is checked in restricted mode.
func TestPreflightChecksOpenClawInRestrictedMode(t *testing.T) {
	d, calls := fixtureDriver(t, "openclaw", false)
	if _, err := probeRuntime(context.Background(), d, "openclaw", true); err != nil {
		t.Fatal(err)
	}
	got := strings.Join(calls(), ",")
	if got != "initialize,gateway:sessions.create,session/new,session/set_config_option,session/prompt" {
		t.Fatal(got)
	}
}

// A runtime whose profile has no restricted setting is still checked, in full mode.
func TestPreflightFallsBackToFullForARuntimeWithoutRestricted(t *testing.T) {
	d, calls := fixtureDriver(t, "goose", false)
	if _, err := probeRuntime(context.Background(), d, "goose", true); err != nil {
		t.Fatal(err)
	}
	if got := strings.Join(calls(), ","); got != "initialize,session/new,session/prompt" {
		t.Fatal(got)
	}
}
