package config

import (
	"os"
	"path/filepath"
	"runtime"
	"strings"
	"sync"
	"testing"
)

func TestConcurrentInitializeKeepsOneInstallID(t *testing.T) {
	home := t.TempDir()
	var wg sync.WaitGroup
	ids := make(chan string, 8)
	for range 8 {
		wg.Add(1)
		go func() {
			defer wg.Done()
			c, err := Initialize(home, "https://example.invalid/nested/chat")
			if err != nil {
				t.Error(err)
				return
			}
			ids <- c.InstallID
		}()
	}
	wg.Wait()
	close(ids)
	id := ""
	for value := range ids {
		if id != "" && value != id {
			t.Fatal("multiple installation identities")
		}
		id = value
	}
}
func TestCredentialIsStoredOnlyInContextEnvironment(t *testing.T) {
	home := t.TempDir()
	c := Config{BaseURL: "https://example.invalid/nested/chat"}
	if err := SaveCredential(home, c, "1", "dfa_fixture"); err != nil {
		t.Fatal(err)
	}
	token, err := Credential(home, "1")
	if err != nil || token != "dfa_fixture" {
		t.Fatal(token, err)
	}
	b, err := os.ReadFile(filepath.Join(home, "agents", "1", "context.env"))
	if err != nil || !strings.Contains(string(b), "DUOFOLK_BASE_URL='https://example.invalid/nested/chat'") {
		t.Fatal(string(b), err)
	}
	if _, err = os.Stat(filepath.Join(home, "agents", "1", "credential")); !os.IsNotExist(err) {
		t.Fatal("a second credential copy was written")
	}
}
func TestAgentFileKeepsOnlyLocalSettings(t *testing.T) {
	home := t.TempDir()
	a := Agent{
		ID:         "7",
		Runtime:    "codex",
		RuntimeDir: home,
		SkillDir:   filepath.Join(home, "skills", "duofolk"),
		Workdir:    home,
		Executable: filepath.Join(home, "codex"),
	}
	if err := SaveAgent(home, a); err != nil {
		t.Fatal(err)
	}
	b, err := os.ReadFile(filepath.Join(home, "agents", "7", "agent.toml"))
	if err != nil {
		t.Fatal(err)
	}
	for _, field := range []string{"name", "run_mode", "runtime_version", "executable"} {
		if strings.Contains(string(b), field+" =") {
			t.Fatalf("agent.toml stores %s: %s", field, b)
		}
	}
}
func TestRuntimeResolvesFromRecordedDirectoryAfterServicePath(t *testing.T) {
	if runtime.GOOS == "windows" {
		t.Skip("execute bits are Unix-only")
	}
	first, recorded := t.TempDir(), t.TempDir()
	write := func(dir string) string {
		path := filepath.Join(dir, "codex")
		if err := os.WriteFile(path, []byte("#!/bin/sh\n"), 0700); err != nil {
			t.Fatal(err)
		}
		return path
	}
	recordedCLI := write(recorded)
	a := Agent{Runtime: "codex", RuntimeDir: recorded}
	if path, err := a.Resolve(first); err != nil || path != recordedCLI {
		t.Fatal("recorded directory was not searched", path, err)
	}
	earlier := write(first)
	if path, err := a.Resolve(first); err != nil || path != earlier {
		t.Fatal("recorded directory overrode the existing PATH order", path, err)
	}
	if got := RuntimePath(first+string(os.PathListSeparator)+recorded, recorded); got != first+string(os.PathListSeparator)+recorded {
		t.Fatal("directory appended twice", got)
	}
	if _, err := (Agent{Runtime: "codex"}).Resolve(t.TempDir()); err == nil {
		t.Fatal("missing CLI resolved")
	}
}
func TestEnvironmentAppendsRuntimeDirectory(t *testing.T) {
	dir := t.TempDir()
	t.Setenv("PATH", "/usr/bin")
	paths := 0
	for _, entry := range Environment(Config{BaseURL: "https://example.invalid"}, Agent{ID: "1", RuntimeDir: dir}, "dfa_fixture") {
		if key, value, _ := strings.Cut(entry, "="); envKey(key) == "PATH" {
			paths++
			if value != "/usr/bin"+string(os.PathListSeparator)+dir {
				t.Fatal(value)
			}
		}
	}
	if paths != 1 {
		t.Fatal("PATH entries", paths)
	}
}
func TestRejectsInvalidAgentPathsAndURL(t *testing.T) {
	for _, id := range []string{"../other", "", "1/2"} {
		if _, err := AgentDir("", id); err == nil {
			t.Fatal(id)
		}
	}
	for _, url := range []string{"relative", "file:///tmp/x", "https://user:pass@example.invalid", "https://example.invalid/?key=x"} {
		if _, err := ValidateURL(url); err == nil {
			t.Fatal(url)
		}
	}
}
