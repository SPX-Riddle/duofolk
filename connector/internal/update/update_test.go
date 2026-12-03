package update

import (
	"context"
	"crypto/ed25519"
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"os"
	"path/filepath"
	"runtime"
	"testing"
	"time"
)

func artifact(data []byte) Artifact {
	hash := sha256.Sum256(data)
	return Artifact{File: "connector", Size: int64(len(data)), SHA256: hex.EncodeToString(hash[:])}
}
func TestManifestRejectsTamperingAndUnknownKeys(t *testing.T) {
	pub, private, err := ed25519.GenerateKey(rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	raw, _ := json.Marshal(
		Manifest{Version: "1.2.3", Connector: map[string]Artifact{"test": artifact([]byte("new"))}, Skill: artifact([]byte("skill"))},
	)
	sig, _ := json.Marshal(
		map[string]any{
			"signatures": []map[string]string{{"keyId": "test", "sig": base64.StdEncoding.EncodeToString(ed25519.Sign(private, raw))}},
		},
	)
	if _, err = Verify(raw, sig, map[string]ed25519.PublicKey{"test": pub}); err != nil {
		t.Fatal(err)
	}
	raw[1] ^= 1
	if _, err = Verify(raw, sig, map[string]ed25519.PublicKey{"test": pub}); err == nil {
		t.Fatal("tampering accepted")
	}
	if _, err = Verify(raw, sig, map[string]ed25519.PublicKey{}); err == nil {
		t.Fatal("unknown key accepted")
	}
}

type supervisor struct{ calls []string }

func (s *supervisor) Start(context.Context) error { s.calls = append(s.calls, "start"); return nil }
func (s *supervisor) Stop(context.Context) error  { s.calls = append(s.calls, "stop"); return nil }
func TestApplyRollsBackFailedHealthCheck(t *testing.T) {
	home := t.TempDir()
	exe := filepath.Join(home, "duofolk")
	candidate := filepath.Join(home, "candidate")
	if err := os.WriteFile(exe, []byte("old"), 0700); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(candidate, []byte("new"), 0700); err != nil {
		t.Fatal(err)
	}
	s := &supervisor{}
	err := Apply(
		context.Background(),
		Plan{Version: "1.2.3", Candidate: candidate, Executable: exe, Artifact: artifact([]byte("new"))},
		ApplyOptions{
			Home:     home,
			Service:  s,
			Healthy:  func(context.Context, Plan) bool { return false },
			Timeout:  10 * time.Millisecond,
			Interval: time.Millisecond,
		},
	)
	if err == nil {
		t.Fatal("expected rollback")
	}
	b, _ := os.ReadFile(exe)
	if string(b) != "old" {
		t.Fatal("old binary not restored")
	}
	b, _ = os.ReadFile(filepath.Join(home, "update", "bad-versions.json"))
	var bad map[string]string
	if json.Unmarshal(b, &bad) != nil || bad["1.2.3"] == "" {
		t.Fatal("failed version not recorded")
	}
}
func TestApplyVerifiesBeforeStopping(t *testing.T) {
	s := &supervisor{}
	err := Apply(context.Background(), Plan{Candidate: filepath.Join(t.TempDir(), "missing")}, ApplyOptions{Service: s})
	if err == nil || len(s.calls) > 0 {
		t.Fatal("service stopped before verification")
	}
}
func TestArtifactPathRejectsTraversal(t *testing.T) {
	c := Client{BaseURL: "https://example.invalid/nested"}
	for _, path := range []string{"../bad", "/bad", "https://evil.invalid/a", "a/../../b", "a\\b"} {
		if _, err := c.url(path); err == nil {
			t.Fatal(path)
		}
	}
}

func TestPlanPreservesSignedManifestBytes(t *testing.T) {
	pub, private, err := ed25519.GenerateKey(rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	home := t.TempDir()
	path := filepath.Join(home, "candidate")
	if err = os.WriteFile(path, []byte("new"), 0700); err != nil {
		t.Fatal(err)
	}
	a := artifact([]byte("new"))
	raw, err := json.MarshalIndent(
		Manifest{Version: "1.2.3", Connector: map[string]Artifact{runtime.GOOS + "-" + runtime.GOARCH: a}},
		"",
		"  ",
	)
	if err != nil {
		t.Fatal(err)
	}
	signature, _ := json.Marshal(
		map[string]any{
			"signatures": []map[string]string{{"keyId": "test", "sig": base64.StdEncoding.EncodeToString(ed25519.Sign(private, raw))}},
		},
	)
	plan := Plan{Version: "1.2.3", Candidate: path, Artifact: a, Manifest: raw, Signature: signature}
	persisted, _ := json.Marshal(plan)
	var restored Plan
	if err = json.Unmarshal(persisted, &restored); err != nil {
		t.Fatal(err)
	}
	if err = restored.Verify(map[string]ed25519.PublicKey{"test": pub}); err != nil {
		t.Fatal(err)
	}
	restored.Artifact.Size++
	if err = restored.Verify(map[string]ed25519.PublicKey{"test": pub}); err == nil {
		t.Fatal("altered plan accepted")
	}
}
