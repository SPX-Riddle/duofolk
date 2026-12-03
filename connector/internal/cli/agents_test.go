package cli

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"testing"

	"github.com/SPX-Riddle/duofolk/connector/internal/config"
	"github.com/SPX-Riddle/duofolk/connector/internal/protocol"
	"github.com/SPX-Riddle/duofolk/connector/internal/store"
)

func TestRemoveReusesOperationAndCreatedAt(t *testing.T) {
	var received map[string]string
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/nested/api/v1/agents/self/uninstall" {
			t.Error(r.URL.Path)
		}
		if r.Header.Get("Authorization") != "Bearer dfa_fixture" {
			t.Error("credential missing")
		}
		_ = json.NewDecoder(r.Body).Decode(&received)
		_ = json.NewEncoder(w).Encode(map[string]any{"code": 200, "data": map[string]bool{"accepted": true}})
	}))
	defer server.Close()
	home := t.TempDir()
	c, err := config.Initialize(home, server.URL+"/nested")
	if err != nil {
		t.Fatal(err)
	}
	a := config.Agent{ID: "1"}
	if err := config.SaveCredential(home, c, a.ID, "dfa_fixture"); err != nil {
		t.Fatal(err)
	}
	dir, _ := config.AgentDir(home, a.ID)
	op := map[string]string{"operationId": "stable-operation", "requestCreatedAt": "2026-11-03 08:00:00"}
	b, _ := json.Marshal(op)
	if err := store.AtomicWrite(filepath.Join(dir, "uninstall-operation.json"), b, 0600); err != nil {
		t.Fatal(err)
	}
	if err := removeAgent(context.Background(), home, a); err != nil {
		t.Fatal(err)
	}
	if received["operationId"] != op["operationId"] || received["requestCreatedAt"] != op["requestCreatedAt"] {
		t.Fatal(received)
	}
	if _, err := os.Stat(dir); !os.IsNotExist(err) {
		t.Fatal("local agent data retained")
	}
	var timestamp protocol.Timestamp
	if json.Unmarshal([]byte(`"`+received["requestCreatedAt"]+`"`), &timestamp) != nil {
		t.Fatal("bad timestamp")
	}
}

func TestAgentConfigCannotChangeRunMode(t *testing.T) {
	edit, _, err := agentCommand().Find([]string{"config"})
	if err != nil {
		t.Fatal(err)
	}
	if edit.Flags().Lookup("run-mode") != nil {
		t.Fatal("run mode must not be switchable in this release")
	}
}

func TestRemovingLastAgentOfRuntimeRemovesItsSkill(t *testing.T) {
	home := t.TempDir()
	skillDir := filepath.Join(t.TempDir(), "skills", "duofolk")
	if err := os.MkdirAll(skillDir, 0700); err != nil {
		t.Fatal(err)
	}
	other := config.Agent{ID: "2", Runtime: "codex", RuntimeDir: home, SkillDir: skillDir, Workdir: home}
	if err := config.SaveAgent(home, other); err != nil {
		t.Fatal(err)
	}
	if err := removeUnusedSkill(home, skillDir); err != nil {
		t.Fatal(err)
	}
	if _, err := os.Stat(skillDir); err != nil {
		t.Fatal("skill removed while another Agent still uses it")
	}
	dir, _ := config.AgentDir(home, other.ID)
	if err := os.RemoveAll(dir); err != nil {
		t.Fatal(err)
	}
	if err := removeUnusedSkill(home, skillDir); err != nil {
		t.Fatal(err)
	}
	if _, err := os.Stat(skillDir); !os.IsNotExist(err) {
		t.Fatal("skill kept after its last Agent was removed")
	}
}
