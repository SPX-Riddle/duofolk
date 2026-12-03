package cli

import (
	"archive/tar"
	"bytes"
	"compress/gzip"
	"context"
	"crypto/ed25519"
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"runtime"
	"sync/atomic"
	"testing"

	"github.com/SPX-Riddle/duofolk/connector/internal/buildinfo"
	"github.com/SPX-Riddle/duofolk/connector/internal/config"
	"github.com/SPX-Riddle/duofolk/connector/internal/update"
)

func TestAutomaticUpdateSkipsDisabledAndBadVersionsAndStagesSignedSkill(t *testing.T) {
	pub, private, err := ed25519.GenerateKey(rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	oldKeys, oldVersion := buildinfo.PublicKeys, buildinfo.Version
	t.Cleanup(func() { buildinfo.PublicKeys, buildinfo.Version = oldKeys, oldVersion })
	keys, _ := json.Marshal(map[string]string{"test": base64.StdEncoding.EncodeToString(pub)})
	buildinfo.PublicKeys, buildinfo.Version = string(keys), "1.0.0"
	var archive bytes.Buffer
	gz := gzip.NewWriter(&archive)
	tarball := tar.NewWriter(gz)
	content := []byte("---\nname: duofolk\ndescription: acceptance fixture\n---\nNEW_SKILL\n")
	if err := tarball.WriteHeader(&tar.Header{Name: "duofolk/SKILL.md", Mode: 0600, Size: int64(len(content))}); err != nil {
		t.Fatal(err)
	}
	if _, err := tarball.Write(content); err != nil {
		t.Fatal(err)
	}
	if err := tarball.Close(); err != nil {
		t.Fatal(err)
	}
	if err := gz.Close(); err != nil {
		t.Fatal(err)
	}
	binary := []byte("verified test candidate")
	artifact := func(name string, data []byte) update.Artifact {
		sum := sha256.Sum256(data)
		return update.Artifact{File: name, Size: int64(len(data)), SHA256: hex.EncodeToString(sum[:])}
	}
	manifest, _ := json.Marshal(update.Manifest{Version: "1.0.1", Connector: map[string]update.Artifact{
		runtime.GOOS + "-" + runtime.GOARCH: artifact("binary", binary),
	}, Skill: artifact("skill.tar.gz", archive.Bytes())})
	signature, _ := json.Marshal(map[string]any{"signatures": []map[string]string{
		{"keyId": "test", "sig": base64.StdEncoding.EncodeToString(ed25519.Sign(private, manifest))},
	}})
	var hits, downloads atomic.Int32
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		hits.Add(1)
		switch r.URL.Path {
		case "/nested/connector/manifest.json":
			_, _ = w.Write(manifest)
		case "/nested/connector/manifest.json.sig":
			_, _ = w.Write(signature)
		case "/nested/connector/binary":
			downloads.Add(1)
			_, _ = w.Write(binary)
		case "/nested/connector/skill.tar.gz":
			downloads.Add(1)
			_, _ = w.Write(archive.Bytes())
		default:
			http.NotFound(w, r)
		}
	}))
	defer server.Close()
	home := t.TempDir()
	c, err := config.Initialize(home, server.URL+"/nested")
	if err != nil {
		t.Fatal(err)
	}
	c.AutoUpdate = false
	if err := config.Save(home, c); err != nil {
		t.Fatal(err)
	}
	if ready, err := stageAutomaticUpdate(context.Background(), home); err != nil || ready || hits.Load() != 0 {
		t.Fatal("disabled updater contacted release server", ready, err)
	}
	c.AutoUpdate = true
	if err := config.Save(home, c); err != nil {
		t.Fatal(err)
	}
	if err := os.MkdirAll(filepath.Join(home, "update"), 0700); err != nil {
		t.Fatal(err)
	}
	bad := filepath.Join(home, "update", "bad-versions.json")
	if err := os.WriteFile(bad, []byte(`{"1.0.1":"previous failure"}`), 0600); err != nil {
		t.Fatal(err)
	}
	if ready, err := stageAutomaticUpdate(context.Background(), home); err != nil || ready || downloads.Load() != 0 {
		t.Fatal("bad version downloaded again", ready, err)
	}
	if err := os.Remove(bad); err != nil {
		t.Fatal(err)
	}
	exe, _ := os.Executable()
	skillDir := filepath.Join(home, "codex-home", "skills", "duofolk")
	if err := config.SaveAgent(home, config.Agent{ID: "1", Runtime: "codex", RuntimeDir: filepath.Dir(exe), SkillDir: skillDir, Workdir: home}); err != nil {
		t.Fatal(err)
	}
	if ready, err := stageAutomaticUpdate(context.Background(), home); err != nil || !ready {
		t.Fatal("signed release did not stage", ready, err)
	}
	installed, err := os.ReadFile(filepath.Join(skillDir, "SKILL.md"))
	if err != nil || !bytes.Equal(installed, content) {
		t.Fatal("skill was not installed into the runtime skill directory before waiting for inactivity", err)
	}
	raw, err := os.ReadFile(filepath.Join(home, "update", "plan.json"))
	if err != nil {
		t.Fatal(err)
	}
	var plan update.Plan
	if err := json.Unmarshal(raw, &plan); err != nil {
		t.Fatal(err)
	}
	if err := plan.Verify(map[string]ed25519.PublicKey{"test": pub}); err != nil {
		t.Fatal(err)
	}
}
