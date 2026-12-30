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
	"path/filepath"
	"testing"
	"time"

	"github.com/SPX-Riddle/duofolk/connector/internal/config"
	"github.com/SPX-Riddle/duofolk/connector/internal/skill"
	"github.com/SPX-Riddle/duofolk/connector/internal/update"
)

// releaseServer serves one signed release at a time; publish replaces it.
type releaseServer struct {
	*httptest.Server
	keys     map[string]ed25519.PublicKey
	private  ed25519.PrivateKey
	manifest []byte
	archive  []byte
}

func newReleaseServer(t *testing.T) *releaseServer {
	t.Helper()
	pub, private, err := ed25519.GenerateKey(rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	r := &releaseServer{keys: map[string]ed25519.PublicKey{"test": pub}, private: private}
	r.Server = httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, req *http.Request) {
		switch req.URL.Path {
		case "/connector/manifest.json":
			_, _ = w.Write(r.manifest)
		case "/connector/manifest.json.sig":
			sig, _ := json.Marshal(map[string]any{"signatures": []map[string]string{
				{"keyId": "test", "sig": base64.StdEncoding.EncodeToString(ed25519.Sign(r.private, r.manifest))},
			}})
			_, _ = w.Write(sig)
		case "/connector/skill.tar.gz":
			_, _ = w.Write(r.archive)
		default:
			http.NotFound(w, req)
		}
	}))
	t.Cleanup(r.Close)
	return r
}

func (r *releaseServer) publish(t *testing.T, version, publishedAt string) {
	t.Helper()
	var archive bytes.Buffer
	gz := gzip.NewWriter(&archive)
	w := tar.NewWriter(gz)
	body := []byte("---\nname: duofolk\n---\n" + version + "\n")
	if err := w.WriteHeader(&tar.Header{Name: "duofolk/SKILL.md", Mode: 0600, Size: int64(len(body))}); err != nil {
		t.Fatal(err)
	}
	_, _ = w.Write(body)
	_ = w.Close()
	_ = gz.Close()
	r.archive = archive.Bytes()
	sum := sha256.Sum256(r.archive)
	// A release always lists connector binaries; this test downloads only the skill.
	binary := update.Artifact{File: "binary", Size: 1, SHA256: hex.EncodeToString(sum[:])}
	r.manifest, _ = json.Marshal(update.Manifest{Version: version, PublishedAt: publishedAt,
		Connector: map[string]update.Artifact{"any": binary},
		Skill:     update.Artifact{File: "skill.tar.gz", Size: int64(len(r.archive)), SHA256: hex.EncodeToString(sum[:])}})
}

// install runs the download that connect, update and the automatic update share.
func (r *releaseServer) install(t *testing.T, agents ...config.Agent) {
	t.Helper()
	client := update.Client{BaseURL: r.URL, Keys: r.keys}
	manifest, err := client.Manifest(context.Background())
	if err != nil {
		t.Fatal(err)
	}
	if err = downloadSkill(context.Background(), client, manifest, agents); err != nil {
		t.Fatal(err)
	}
}

func reported(t *testing.T, a config.Agent) int64 {
	t.Helper()
	if info := skill.Installed(a.SkillDir); info != nil {
		return info.ReleasedAtMs
	}
	return 0
}

func ms(published string) int64 {
	at, _ := time.Parse("2006-01-02 15:04:05", published)
	return at.UnixMilli()
}

// Two Agents of one runtime share its skill directory. After B installs a newer release, A
// reports that release too, because the release is recorded with the installed files. An Agent
// of another runtime keeps its own.
func TestAgentsSharingASkillDirectoryReportTheInstalledRelease(t *testing.T) {
	r := newReleaseServer(t)
	root := t.TempDir()
	shared := filepath.Join(root, "codex", "skills", "duofolk")
	a := config.Agent{ID: "1", Runtime: "codex", SkillDir: shared}
	b := config.Agent{ID: "2", Runtime: "codex", SkillDir: shared}
	other := config.Agent{ID: "3", Runtime: "claude", SkillDir: filepath.Join(root, "claude", "skills", "duofolk")}
	r.publish(t, "1.0.0", "2026-12-01 08:00:00")
	r.install(t, a)
	r.install(t, other)
	if reported(t, a) != ms("2026-12-01 08:00:00") {
		t.Fatal("first install", reported(t, a))
	}
	r.publish(t, "1.0.1", "2026-12-09 08:00:00")
	r.install(t, b)
	if reported(t, a) != ms("2026-12-09 08:00:00") || reported(t, b) != ms("2026-12-09 08:00:00") {
		t.Fatal("an Agent of the shared directory reports a release that is no longer installed", reported(t, a), reported(t, b))
	}
	if reported(t, other) != ms("2026-12-01 08:00:00") {
		t.Fatal("another skill directory changed", reported(t, other))
	}
}
