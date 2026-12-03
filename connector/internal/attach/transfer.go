// Package attach moves attachment files between the instance and the local cache.
package attach

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"sync"
	"time"
	"unicode"
	"unicode/utf8"

	"github.com/SPX-Riddle/duofolk/connector/internal/protocol"
)

// Poster calls an authenticated instance HTTP API with the Agent token.
type Poster interface {
	Post(ctx context.Context, path string, body, result any) error
}

// Transfer moves attachment files between the instance and the local cache under Root.
type Transfer struct {
	Root   string
	Secure bool
	Client *http.Client
	API    Poster
	mu     sync.Mutex
	inUse  map[string]int
	names  map[string]string
}

func (t *Transfer) client() *http.Client {
	if t.Client != nil {
		return t.Client
	}
	return &http.Client{Timeout: 2 * time.Minute, CheckRedirect: func(req *http.Request, via []*http.Request) error {
		if len(via) > 5 {
			return fmt.Errorf("too many redirects")
		}
		if via[0].URL.Scheme == "https" && req.URL.Scheme != "https" {
			return fmt.Errorf("insecure redirect")
		}
		return nil
	}}
}

// SafeName turns an attachment name into a file name that is safe on every platform.
func SafeName(name string) string {
	name = strings.ReplaceAll(name, "\\", "/")
	name = filepath.Base(name)
	name = strings.Map(func(r rune) rune {
		if unicode.IsControl(r) || strings.ContainsRune(`<>:"/\|?*`, r) {
			return '_'
		}
		return r
	}, name)
	name = strings.Trim(name, " .")
	if name == "" || name == "." || name == ".." {
		name = "attachment"
	}
	upper := strings.ToUpper(strings.Split(name, ".")[0])
	if upper == "CON" || upper == "PRN" || upper == "AUX" || upper == "NUL" || strings.HasPrefix(upper, "COM") ||
		strings.HasPrefix(upper, "LPT") {
		name = "_" + name
	}
	for len(name) > 180 {
		_, size := utf8.DecodeLastRuneInString(name)
		name = name[:len(name)-size]
	}
	return name
}
func (t *Transfer) directory(key string) (string, error) {
	segment := key
	if !regexp.MustCompile(`^[a-z0-9_-]{1,128}$`).MatchString(segment) {
		sum := sha256.Sum256([]byte(key))
		segment = SafeName(key) + "-" + hex.EncodeToString(sum[:8])
	}
	dir := filepath.Join(t.Root, segment)
	if err := os.MkdirAll(dir, 0700); err != nil {
		return "", err
	}
	root, err := filepath.EvalSymlinks(t.Root)
	if err != nil {
		return "", err
	}
	actual, err := filepath.EvalSymlinks(dir)
	if err != nil {
		return "", err
	}
	relative, err := filepath.Rel(root, actual)
	if err != nil || relative == ".." || strings.HasPrefix(relative, ".."+string(filepath.Separator)) {
		return "", fmt.Errorf("attachment directory escapes cache")
	}
	return dir, nil
}

// Prepare downloads the attachments of turn and returns both forms of the message with local paths,
// the image paths, and a function that releases the files.
func (t *Transfer) Prepare(ctx context.Context, turn protocol.Turn) (string, string, []string, func(), error) {
	message := turn.Prompt.Message
	withHistory := turn.Prompt.MessageWithHistory
	paths := []string{}
	images := []string{}
	dir, err := t.directory(turn.ContextKey)
	if err != nil {
		return "", "", nil, func() {}, err
	}
	// Pin the directory before resolving cached files. Pinning only after
	// Download returned allowed cleanup to remove an old cache in that gap.
	t.mu.Lock()
	if t.inUse == nil {
		t.inUse = map[string]int{}
	}
	t.inUse[dir]++
	t.mu.Unlock()
	release := func() {
		t.mu.Lock()
		defer t.mu.Unlock()
		t.inUse[dir]--
		if t.inUse[dir] == 0 {
			delete(t.inUse, dir)
		}
		for _, p := range paths {
			t.inUse[p]--
			if t.inUse[p] == 0 {
				delete(t.inUse, p)
			}
		}
	}
	for _, file := range turn.Attachments {
		path, err := t.Download(ctx, turn, file)
		if err != nil {
			release()
			return "", "", nil, func() {}, err
		}
		t.mu.Lock()
		t.inUse[path]++
		t.mu.Unlock()
		paths = append(paths, path)
		message = strings.ReplaceAll(message, "{{attachment:"+file.ID+"}}", path)
		withHistory = strings.ReplaceAll(withHistory, "{{attachment:"+file.ID+"}}", path)
		if strings.HasPrefix(file.MIME, "image/") {
			images = append(images, path)
		}
	}
	return message, withHistory, images, release, nil
}

// Download fetches one attachment into the cache and returns its path.
func (t *Transfer) Download(ctx context.Context, turn protocol.Turn, file protocol.Attachment) (string, error) {
	if file.Size < 0 || file.Size > protocol.MaxFileBytes || len(file.SHA256) != 64 {
		return "", protocol.Fail("ATTACHMENT_UNAVAILABLE", "invalid attachment metadata")
	}
	dir, err := t.directory(turn.ContextKey)
	if err != nil {
		return "", err
	}
	name := SafeName(file.Name)
	t.mu.Lock()
	if t.names == nil {
		t.names = map[string]string{}
	}
	key := strings.ToLower(filepath.Join(dir, name))
	owner := t.names[key]
	dest := filepath.Join(dir, name)
	cachedInfo, existsErr := os.Lstat(dest)
	if existsErr == nil && !cachedInfo.Mode().IsRegular() {
		t.mu.Unlock()
		return "", protocol.Fail("ATTACHMENT_UNAVAILABLE", "unsafe cached attachment")
	}
	conflict := owner != "" && owner != file.ID || existsErr == nil && check(dest, file.Size, file.SHA256) != nil
	if conflict {
		extension := filepath.Ext(name)
		suffix := file.ID
		if !regexp.MustCompile(`^[0-9]{1,20}$`).MatchString(suffix) {
			sum := sha256.Sum256([]byte(file.ID))
			suffix = hex.EncodeToString(sum[:6])
		}
		name = strings.TrimSuffix(name, extension) + "-" + suffix + extension
		dest = filepath.Join(dir, name)
		key = strings.ToLower(dest)
	}
	t.names[key] = file.ID
	t.mu.Unlock()
	// An expired platform reference must not reuse cached bytes.
	if !file.ExpiresAt.IsZero() && time.Now().After(file.ExpiresAt.Time) {
		return "", protocol.Fail("ATTACHMENT_UNAVAILABLE", "attachment URL expired")
	}
	if info, err := os.Lstat(dest); err == nil {
		if !info.Mode().IsRegular() {
			return "", protocol.Fail("ATTACHMENT_UNAVAILABLE", "unsafe cached attachment")
		}
		if check(dest, file.Size, file.SHA256) == nil {
			return dest, nil
		}
	}

	// The server renders a turn when it sends it, so the signed URL is fresh.
	for attempt := 0; attempt < 2; attempt++ {
		if err = t.download(ctx, file, dest); err == nil {
			return dest, nil
		}
	}
	return "", protocol.Fail("ATTACHMENT_UNAVAILABLE", "attachment download or integrity check failed")
}
func (t *Transfer) download(ctx context.Context, file protocol.Attachment, dest string) error {
	u, err := url.Parse(file.URL)
	if err != nil || (u.Scheme != "http" && u.Scheme != "https") || t.Secure && u.Scheme != "https" {
		return fmt.Errorf("invalid attachment URL scheme")
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, file.URL, nil)
	if err != nil {
		return err
	}
	res, err := t.client().Do(req)
	if err != nil {
		return err
	}
	defer res.Body.Close()
	if res.StatusCode != 200 {
		return fmt.Errorf("download returned %d", res.StatusCode)
	}
	f, err := os.CreateTemp(filepath.Dir(dest), ".download-*")
	if err != nil {
		return err
	}
	defer os.Remove(f.Name())
	defer f.Close()
	if err = f.Chmod(0600); err != nil {
		return err
	}
	n, err := io.Copy(f, io.LimitReader(res.Body, protocol.MaxFileBytes+1))
	if err != nil || n != file.Size {
		return fmt.Errorf("attachment size mismatch")
	}
	if err = f.Sync(); err != nil {
		return err
	}
	if err = f.Close(); err != nil {
		return err
	}
	if err = check(f.Name(), file.Size, file.SHA256); err != nil {
		return err
	}
	return os.Rename(f.Name(), dest)
}
func check(path string, size int64, digest string) error {
	f, err := os.Open(path)
	if err != nil {
		return err
	}
	defer f.Close()
	hash := sha256.New()
	n, err := io.Copy(hash, io.LimitReader(f, protocol.MaxFileBytes+1))
	if err != nil || n != size || !strings.EqualFold(hex.EncodeToString(hash.Sum(nil)), digest) {
		return fmt.Errorf("attachment integrity mismatch")
	}
	return nil
}

// Upload sends the file at path as an attachment of turn and returns its attachment ID.
func (t *Transfer) Upload(ctx context.Context, turn protocol.Turn, path, purpose string) (string, error) {
	f, err := os.Open(path)
	if err != nil {
		return "", fmt.Errorf("file not found")
	}
	defer f.Close()
	info, err := f.Stat()
	if err != nil || !info.Mode().IsRegular() {
		return "", fmt.Errorf("not a regular file")
	}
	if info.Size() > protocol.MaxFileBytes {
		return "", fmt.Errorf("file exceeds 20 MiB")
	}
	temp, err := os.CreateTemp("", "duofolk-upload-*")
	if err != nil {
		return "", err
	}
	defer os.Remove(temp.Name())
	defer temp.Close()
	hash := sha256.New()
	n, err := io.Copy(io.MultiWriter(temp, hash), io.LimitReader(f, protocol.MaxFileBytes+1))
	if err != nil || n > protocol.MaxFileBytes {
		return "", fmt.Errorf("file exceeds 20 MiB")
	}
	if _, err = temp.Seek(0, 0); err != nil {
		return "", err
	}
	name := SafeName(filepath.Base(path))
	mime := "application/octet-stream"
	if purpose == "replyFullText" {
		name = "reply.md"
		mime = "text/markdown; charset=utf-8"
	}
	if t.API == nil {
		return "", fmt.Errorf("upload authorization failed")
	}
	digest := hex.EncodeToString(hash.Sum(nil))
	request := map[string]any{
		"conversationId":  turn.Conversation.ID,
		"turnId":          turn.TurnID,
		"name":            name,
		"mimeType":        mime,
		"size":            n,
		"sha256":          digest,
		"clientRequestId": uploadRequestID(turn.TurnID, purpose, name, digest),
	}
	if purpose != "" && purpose != "normal" {
		request["purpose"] = purpose
	}
	var value struct {
		AttachmentID string            `json:"attachmentId"`
		UploadURL    string            `json:"uploadUrl"`
		Method       string            `json:"method"`
		Headers      map[string]string `json:"headers"`
		Reused       bool              `json:"reused"`
	}
	if err = t.API.Post(ctx, "/api/v1/attachments", request, &value); err != nil {
		return "", fmt.Errorf("upload authorization failed")
	}
	if value.Reused {
		return value.AttachmentID, nil
	}
	u, err := url.Parse(value.UploadURL)
	if err != nil || (u.Scheme != "http" && u.Scheme != "https") || t.Secure && u.Scheme != "https" {
		return "", fmt.Errorf("invalid upload URL")
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodPut, value.UploadURL, temp)
	if err != nil {
		return "", err
	}
	req.ContentLength = n
	for key, value := range value.Headers {
		req.Header.Set(key, value)
	}
	res, err := t.client().Do(req)
	if err != nil {
		return "", fmt.Errorf("upload failed")
	}
	defer res.Body.Close()
	if res.StatusCode < 200 || res.StatusCode >= 300 {
		return "", fmt.Errorf("upload rejected")
	}
	return value.AttachmentID, nil
}

// Clean removes cached files older than seven days that are not in use.
func (t *Transfer) Clean(now time.Time) error {
	return filepath.WalkDir(t.Root, func(path string, entry os.DirEntry, err error) error {
		if os.IsNotExist(err) {
			return nil
		}
		if err != nil {
			return err
		}
		if entry.IsDir() {
			return nil
		}
		info, err := entry.Info()
		if err != nil {
			return err
		}
		if now.Sub(info.ModTime()) < 7*24*time.Hour {
			return nil
		}
		t.mu.Lock()
		defer t.mu.Unlock()
		if t.inUse[path] > 0 || t.inUse[filepath.Dir(path)] > 0 {
			return nil
		}
		if err := os.Remove(path); err != nil {
			return err
		}
		delete(t.names, strings.ToLower(path))
		return nil
	})
}

// uploadRequestID is stable for the same file in the same turn, so a retried
// upload reuses its attachment instead of creating another one.
func uploadRequestID(turn, purpose, name, digest string) string {
	sum := sha256.Sum256([]byte(purpose + "\x00" + name + "\x00" + digest))
	return "turn-" + turn + "-" + hex.EncodeToString(sum[:16])
}
