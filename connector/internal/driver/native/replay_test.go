package native

import (
	"bufio"
	"context"
	"encoding/json"
	"errors"
	"io"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/SPX-Riddle/duofolk/connector/internal/driver"
	"github.com/SPX-Riddle/duofolk/connector/internal/process"
)

// This subprocess models protocol events; it is not a recording of a real model.
func TestRuntimeFixtureProcess(t *testing.T) {
	if os.Getenv("DUOFOLK_RUNTIME_FIXTURE") != "1" {
		return
	}
	scanner := bufio.NewScanner(os.Stdin)
	writer := json.NewEncoder(os.Stdout)
	for scanner.Scan() {
		var v map[string]any
		_ = json.Unmarshal(scanner.Bytes(), &v)
		if path := os.Getenv("DUOFOLK_REPLAY_FILE"); path != "" {
			data, err := os.ReadFile(path)
			if err != nil {
				os.Exit(2)
			}
			_, _ = os.Stdout.Write(data)
			continue
		}
		// An ACP agent that offers one login method; authenticate fails when asked to.
		switch v["method"] {
		case "initialize":
			_ = writer.Encode(map[string]any{"jsonrpc": "2.0", "id": v["id"], "result": map[string]any{
				"protocolVersion": 1, "authMethods": []map[string]string{{"id": "fixture_login"}},
			}})
		case "authenticate":
			if os.Getenv("DUOFOLK_FIXTURE_AUTH") == "required" {
				_ = writer.Encode(map[string]any{"jsonrpc": "2.0", "id": v["id"], "error": map[string]any{"code": -32000, "message": "Authentication required"}})
			} else {
				_ = writer.Encode(map[string]any{"jsonrpc": "2.0", "id": v["id"], "result": map[string]any{}})
			}
		}
		switch v["type"] {
		case "user":
			if failure := os.Getenv("DUOFOLK_FIXTURE_FAILURE"); failure != "" {
				_ = writer.Encode(
					map[string]any{"type": "result", "subtype": "error_during_execution", "is_error": true, "errors": []string{failure}},
				)
				continue
			}
			_ = writer.Encode(map[string]any{"type": "system", "subtype": "status", "message": "startup noise"})
			_ = writer.Encode(map[string]any{"type": "system", "subtype": "init", "model": "fixture-model"})
			_ = writer.Encode(
				map[string]any{
					"type":  "stream_event",
					"event": map[string]any{"delta": map[string]string{"type": "thinking_delta", "thinking": "private reasoning"}},
				},
			)
			_ = writer.Encode(
				map[string]any{
					"type":  "stream_event",
					"event": map[string]any{"delta": map[string]string{"type": "text_delta", "text": "draft"}},
				},
			)
			_ = writer.Encode(map[string]any{"type": "result", "result": "final answer", "is_error": false})
		case "prompt":
			_ = writer.Encode(map[string]any{"type": "response", "command": "prompt", "success": true})
			_ = writer.Encode(
				map[string]any{
					"type": "message_end",
					"message": map[string]any{
						"role":    "assistant",
						"model":   "fixture-model",
						"content": []map[string]string{{"type": "text", "text": "draft"}},
					},
				},
			)
			_ = writer.Encode(map[string]any{"type": "agent_end"})
			_ = writer.Encode(
				map[string]any{
					"type": "message_end",
					"message": map[string]any{
						"role":    "assistant",
						"model":   "fixture-model",
						"content": []map[string]string{{"type": "text", "text": "final answer"}},
					},
				},
			)
			_ = writer.Encode(map[string]any{"type": "agent_settled"})
		}
	}
	os.Exit(0)
}
func fixtureProcess(t *testing.T) *process.Process {
	t.Helper()
	exe, err := os.Executable()
	if err != nil {
		t.Fatal(err)
	}
	p, err := process.Start(
		context.Background(),
		exe,
		[]string{"-test.run=^TestRuntimeFixtureProcess$"},
		append(os.Environ(), "DUOFOLK_RUNTIME_FIXTURE=1"),
		t.TempDir(),
		io.Discard,
	)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = p.Close() })
	return p
}
func TestClaudeUsesFinalResultAndSeparatesReasoning(t *testing.T) {
	s := &claudeSession{process: fixtureProcess(t), id: "fixture"}
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	events := make(chan driver.Event, 8)
	out, err := s.Run(ctx, driver.Input{Message: "test"}, events)
	if err != nil || out.Text != "final answer" || out.Model != "fixture-model" {
		t.Fatal(out, err)
	}
	if len(events) != 2 {
		t.Fatal("noise leaked into events")
	}
	if e := <-events; e.Kind != driver.Reasoning {
		t.Fatal("event classification failed", e)
	}
	if e := <-events; e.Kind != driver.Text || e.Text != "draft" {
		t.Fatal("text deltas must stream", e)
	}
}

func TestClaudeRecoveryRequiresConfirmedMissingSession(t *testing.T) {
	for _, item := range []struct {
		message string
		missing bool
	}{
		{"No conversation found with session ID: fixture", true},
		{"Provider temporarily unavailable", false},
	} {
		t.Run(item.message, func(t *testing.T) {
			t.Setenv("DUOFOLK_FIXTURE_FAILURE", item.message)
			s := &claudeSession{process: fixtureProcess(t), id: "fixture", resumed: true}
			_, err := s.Run(context.Background(), driver.Input{Message: "test"}, make(chan driver.Event, 8))
			if err == nil || errors.Is(err, errClaudeSessionMissing) != item.missing {
				t.Fatal(err)
			}
		})
	}
}
func TestPiWaitsForSettledAndUsesLastAssistant(t *testing.T) {
	s := &piSession{process: fixtureProcess(t), id: "fixture"}
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	out, err := s.Run(ctx, driver.Input{Message: "test"}, make(chan driver.Event, 8))
	if err != nil || out.Text != "final answer" {
		t.Fatal(out, err)
	}
}
func TestImageMimeComesFromBytes(t *testing.T) {
	path := filepath.Join(t.TempDir(), "misleading.jpg")
	if err := os.WriteFile(path, []byte("not an image"), 0600); err != nil {
		t.Fatal(err)
	}
	if _, _, err := imageData(path); err == nil {
		t.Fatal("extension trusted without checking data")
	}
}
func TestOpenCodeOverridesApprovalWithoutLosingOtherSettings(t *testing.T) {
	env, err := opencodeEnvironment([]string{`OPENCODE_CONFIG_CONTENT={"model":"fixture/model","permission":"allow"}`, "OTHER=value"})
	if err != nil {
		t.Fatal(err)
	}
	var values map[string]any
	for _, entry := range env {
		key, value, _ := strings.Cut(entry, "=")
		if key == "OPENCODE_CONFIG_CONTENT" {
			if err = json.Unmarshal([]byte(value), &values); err != nil {
				t.Fatal(err)
			}
		}
	}
	if values["model"] != "fixture/model" || values["permission"].(map[string]any)["*"] != "ask" {
		t.Fatal(values)
	}
}
func TestKiloOverridesApprovalInItsOwnVariable(t *testing.T) {
	env, err := kiloEnvironment([]string{
		`KILO_CONFIG_CONTENT={"model":"fixture/model","permission":{"bash":"allow"}}`,
		`OPENCODE_CONFIG_CONTENT={"permission":"allow"}`,
	})
	if err != nil {
		t.Fatal(err)
	}
	values := map[string]map[string]any{}
	for _, entry := range env {
		key, value, _ := strings.Cut(entry, "=")
		var parsed map[string]any
		if err = json.Unmarshal([]byte(value), &parsed); err != nil {
			t.Fatal(err)
		}
		values[key] = parsed
	}
	kilo := values["KILO_CONFIG_CONTENT"]
	permission, _ := kilo["permission"].(map[string]any)
	if len(env) != 2 || kilo["model"] != "fixture/model" || permission["*"] != "ask" || permission["bash"] != nil ||
		values["OPENCODE_CONFIG_CONTENT"]["permission"] != "allow" {
		t.Fatal(env)
	}
	if _, err = kiloEnvironment([]string{"KILO_CONFIG_CONTENT=not json"}); err == nil {
		t.Fatal("invalid inline configuration accepted")
	}
}
