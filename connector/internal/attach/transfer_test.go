package attach

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/SPX-Riddle/duofolk/connector/internal/protocol"
)

func metadata(url string, data []byte) protocol.Attachment {
	hash := sha256.Sum256(data)
	return protocol.Attachment{
		ID:        "1",
		Name:      "report.txt",
		URL:       url,
		Size:      int64(len(data)),
		SHA256:    hex.EncodeToString(hash[:]),
		ExpiresAt: protocol.UTC(time.Now().Add(time.Hour)),
	}
}
func TestDownloadChecksSizeDigestAndSafePath(t *testing.T) {
	body := []byte("hello")
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { _, _ = w.Write(body) }))
	defer server.Close()
	transfer := &Transfer{Root: t.TempDir()}
	turn := protocol.Turn{ContextKey: "context"}
	file := metadata(server.URL, body)
	file.Name = "../../CON.txt"
	path, err := transfer.Download(context.Background(), turn, file)
	if err != nil {
		t.Fatal(err)
	}
	relative, _ := filepath.Rel(transfer.Root, path)
	if strings.HasPrefix(relative, "..") || !strings.Contains(filepath.Base(path), "_CON") {
		t.Fatal(path)
	}
	file.ID = "2"
	file.SHA256 = strings.Repeat("0", 64)
	if _, err = transfer.Download(context.Background(), turn, file); err == nil {
		t.Fatal("digest mismatch accepted")
	}
}
func TestExpiredReferenceCannotReuseCachedBytes(t *testing.T) {
	body := []byte("hello")
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { _, _ = w.Write(body) }))
	defer server.Close()
	transfer := &Transfer{Root: t.TempDir()}
	turn := protocol.Turn{ContextKey: "context"}
	file := metadata(server.URL, body)
	if _, err := transfer.Download(context.Background(), turn, file); err != nil {
		t.Fatal(err)
	}
	file.ExpiresAt = protocol.UTC(time.Now().Add(-time.Minute))
	if _, err := transfer.Download(context.Background(), turn, file); err == nil {
		t.Fatal("expired authorization bypassed by cache")
	}
}
func TestCleanupKeepsInUseFilesAndSourceOutsideCache(t *testing.T) {
	root := t.TempDir()
	file := filepath.Join(root, "cached")
	if err := os.WriteFile(file, []byte("data"), 0600); err != nil {
		t.Fatal(err)
	}
	old := time.Now().Add(-8 * 24 * time.Hour)
	_ = os.Chtimes(file, old, old)
	transfer := &Transfer{Root: root, inUse: map[string]int{file: 1}}
	if err := transfer.Clean(time.Now()); err != nil {
		t.Fatal(err)
	}
	if _, err := os.Stat(file); err != nil {
		t.Fatal(err)
	}
	transfer.inUse[file] = 0
	if err := transfer.Clean(time.Now()); err != nil {
		t.Fatal(err)
	}
	if _, err := os.Stat(file); !os.IsNotExist(err) {
		t.Fatal("old cache not removed")
	}
}

func TestPreservesFilenameAndSuffixesCaseInsensitiveCollisions(t *testing.T) {
	body := []byte("hello")
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { _, _ = w.Write(body) }))
	defer server.Close()
	transfer := &Transfer{Root: t.TempDir()}
	turn := protocol.Turn{ContextKey: "context-1"}
	a := metadata(server.URL, body)
	first, err := transfer.Download(context.Background(), turn, a)
	if err != nil {
		t.Fatal(err)
	}
	if filepath.Base(first) != "report.txt" || filepath.Base(filepath.Dir(first)) != "context-1" {
		t.Fatal(first)
	}
	a.ID = "2"
	a.Name = "REPORT.txt"
	second, err := transfer.Download(context.Background(), turn, a)
	if err != nil {
		t.Fatal(err)
	}
	if filepath.Base(second) != "REPORT-2.txt" {
		t.Fatal(second)
	}
}
func TestSafeNameFitsFilesystemBytes(t *testing.T) {
	name := SafeName(strings.Repeat("中", 180) + ".txt")
	if len(name) > 180 {
		t.Fatal("multibyte name exceeds byte limit")
	}
}

func TestCleanupKeepsDirectoryPinnedDuringPreparation(t *testing.T) {
	transfer := &Transfer{Root: t.TempDir()}
	_, _, _, release, err := transfer.Prepare(context.Background(), protocol.Turn{ContextKey: "context"})
	if err != nil {
		t.Fatal(err)
	}
	path := filepath.Join(transfer.Root, "context", "old-cache")
	if err = os.WriteFile(path, []byte("cached"), 0600); err != nil {
		t.Fatal(err)
	}
	old := time.Now().Add(-8 * 24 * time.Hour)
	if err = os.Chtimes(path, old, old); err != nil {
		t.Fatal(err)
	}
	if err = transfer.Clean(time.Now()); err != nil {
		t.Fatal(err)
	}
	if _, err = os.Stat(path); err != nil {
		t.Fatal("preparation did not pin its cache directory", err)
	}
	release()
	if err = transfer.Clean(time.Now()); err != nil {
		t.Fatal(err)
	}
	if _, err = os.Stat(path); !os.IsNotExist(err) {
		t.Fatal("released cache was not cleaned")
	}
}

type poster struct {
	paths  []string
	bodies []map[string]any
	url    string
}

func (p *poster) Post(_ context.Context, path string, body, result any) error {
	p.paths = append(p.paths, path)
	p.bodies = append(p.bodies, body.(map[string]any))
	value := result.(*struct {
		AttachmentID string            `json:"attachmentId"`
		UploadURL    string            `json:"uploadUrl"`
		Method       string            `json:"method"`
		Headers      map[string]string `json:"headers"`
		Reused       bool              `json:"reused"`
	})
	value.AttachmentID, value.UploadURL, value.Method = "9001", p.url, "PUT"
	return nil
}
func TestUploadUsesHTTPAttachmentsWithTurnAndStableRequest(t *testing.T) {
	var uploaded []byte
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodPut {
			t.Error("upload must PUT", r.Method)
		}
		uploaded = make([]byte, r.ContentLength)
		_, _ = r.Body.Read(uploaded)
	}))
	defer server.Close()
	api := &poster{url: server.URL}
	transfer := &Transfer{Root: t.TempDir(), API: api}
	path := filepath.Join(t.TempDir(), "report.txt")
	if err := os.WriteFile(path, []byte("hello"), 0600); err != nil {
		t.Fatal(err)
	}
	turn := protocol.Turn{TurnID: "7001"}
	turn.Conversation.ID = "4201"
	for range 2 {
		if id, err := transfer.Upload(context.Background(), turn, path, "normal"); err != nil || id != "9001" {
			t.Fatal(id, err)
		}
	}
	if _, err := transfer.Upload(context.Background(), turn, path, "replyFullText"); err != nil {
		t.Fatal(err)
	}
	if api.paths[0] != "/api/v1/attachments" || string(uploaded) != "hello" {
		t.Fatal(api.paths, string(uploaded))
	}
	first, retry, full := api.bodies[0], api.bodies[1], api.bodies[2]
	if first["turnId"] != "7001" || first["conversationId"] != "4201" || first["purpose"] != nil {
		t.Fatal(first)
	}
	if first["clientRequestId"] != retry["clientRequestId"] || first["clientRequestId"] == full["clientRequestId"] {
		t.Fatal("retries must reuse their request ID and other files must not", first, retry, full)
	}
	if full["purpose"] != "replyFullText" || full["name"] != "reply.md" || len(full["clientRequestId"].(string)) > 64 {
		t.Fatal(full)
	}
}
