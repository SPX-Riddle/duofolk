package cli

import (
	"os"
	"path/filepath"
	"strings"
	"testing"

	"github.com/SPX-Riddle/duofolk/connector/internal/config"
)

func TestReplayedOnboardingDoesNotRewriteExistingAgent(t *testing.T) {
	home := t.TempDir()
	c := config.Config{BaseURL: "https://example.org", InstallID: "test-install"}
	original := config.Agent{
		ID:         "11085",
		Runtime:    "pi",
		RuntimeDir: home,
		SkillDir:   home,
		Workdir:    home,
	}
	if err := config.SaveAgent(home, original); err != nil {
		t.Fatal(err)
	}
	if err := config.SaveCredential(home, c, original.ID, "dfa_11085_original"); err != nil {
		t.Fatal(err)
	}
	dir, _ := config.AgentDir(home, original.ID)
	sessions := filepath.Join(dir, "sessions.json")
	if err := os.WriteFile(sessions, []byte("keep this session\n"), 0600); err != nil {
		t.Fatal(err)
	}
	before := snapshot(t, dir)

	requested := original
	requested.Workdir = filepath.Join(home, "different")
	if err := saveOnboardingAgent(home, c, requested, "dfa_11085_replacement", true); err != nil {
		t.Fatal(err)
	}

	after := snapshot(t, dir)
	for _, name := range []string{"agent.toml", "context.env", "sessions.json"} {
		if before[name] != after[name] {
			t.Fatalf("replay rewrote %s", name)
		}
	}
}

func TestReplayedOnboardingRejectsRuntimeChangeWithoutRewriting(t *testing.T) {
	home := t.TempDir()
	c := config.Config{BaseURL: "https://example.org", InstallID: "test-install"}
	original := config.Agent{
		ID:         "11085",
		Runtime:    "pi",
		RuntimeDir: home,
		SkillDir:   home,
		Workdir:    home,
	}
	if err := config.SaveAgent(home, original); err != nil {
		t.Fatal(err)
	}
	if err := config.SaveCredential(home, c, original.ID, "dfa_11085_original"); err != nil {
		t.Fatal(err)
	}
	dir, _ := config.AgentDir(home, original.ID)
	before := snapshot(t, dir)

	requested := original
	requested.Runtime = "opencode"
	err := saveOnboardingAgent(home, c, requested, "dfa_11085_replacement", true)
	if err == nil || !strings.Contains(err.Error(), "request a new code") {
		t.Fatalf("unexpected error: %v", err)
	}

	after := snapshot(t, dir)
	for _, name := range []string{"agent.toml", "context.env"} {
		if before[name] != after[name] {
			t.Fatalf("runtime mismatch rewrote %s", name)
		}
	}
}

func TestReplayedOnboardingRestoresMissingLocalConfiguration(t *testing.T) {
	home := t.TempDir()
	c := config.Config{BaseURL: "https://example.org", InstallID: "test-install"}
	requested := config.Agent{
		ID:         "11085",
		Runtime:    "pi",
		RuntimeDir: home,
		SkillDir:   home,
		Workdir:    home,
	}

	if err := saveOnboardingAgent(home, c, requested, "dfa_11085_restored", true); err != nil {
		t.Fatal(err)
	}
	loaded, err := config.LoadAgent(home, requested.ID)
	if err != nil {
		t.Fatal(err)
	}
	if loaded.Runtime != requested.Runtime {
		t.Fatalf("runtime = %q, want %q", loaded.Runtime, requested.Runtime)
	}
	token, err := config.Credential(home, requested.ID)
	if err != nil {
		t.Fatal(err)
	}
	if token != "dfa_11085_restored" {
		t.Fatal("restored credential is missing")
	}
}

func TestReplayedOnboardingRestoresMissingCredentialWithoutRewritingAgent(t *testing.T) {
	home := t.TempDir()
	c := config.Config{BaseURL: "https://example.org", InstallID: "test-install"}
	original := config.Agent{
		ID:         "11085",
		Runtime:    "pi",
		RuntimeDir: home,
		SkillDir:   home,
		Workdir:    home,
	}
	if err := config.SaveAgent(home, original); err != nil {
		t.Fatal(err)
	}
	dir, _ := config.AgentDir(home, original.ID)
	sessions := filepath.Join(dir, "sessions.json")
	if err := os.WriteFile(sessions, []byte("keep this session\n"), 0600); err != nil {
		t.Fatal(err)
	}
	before := snapshot(t, dir)

	requested := original
	requested.Workdir = filepath.Join(home, "different")
	if err := saveOnboardingAgent(home, c, requested, "dfa_11085_restored", true); err != nil {
		t.Fatal(err)
	}

	after := snapshot(t, dir)
	for _, name := range []string{"agent.toml", "sessions.json"} {
		if before[name] != after[name] {
			t.Fatalf("replay rewrote %s", name)
		}
	}
	token, err := config.Credential(home, original.ID)
	if err != nil {
		t.Fatal(err)
	}
	if token != "dfa_11085_restored" {
		t.Fatalf("credential = %q, want %q", token, "dfa_11085_restored")
	}
}

func snapshot(t *testing.T, dir string) map[string]string {
	t.Helper()
	out := map[string]string{}
	for _, name := range []string{"agent.toml", "context.env", "sessions.json"} {
		data, err := os.ReadFile(filepath.Join(dir, name))
		if err == nil {
			out[name] = string(data)
		}
	}
	return out
}
