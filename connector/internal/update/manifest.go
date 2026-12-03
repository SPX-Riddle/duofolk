package update

import (
	"context"
	"crypto/ed25519"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"os"
	"path"
	"path/filepath"
	"strings"
	"time"

	"github.com/SPX-Riddle/duofolk/connector/internal/buildinfo"
	"github.com/SPX-Riddle/duofolk/connector/internal/store"
)

// Artifact is a downloadable file of a release.
type Artifact struct {
	File   string `json:"file"`
	Size   int64  `json:"size"`
	SHA256 string `json:"sha256"`
}

// Manifest lists the artifacts of one release.
type Manifest struct {
	Version     string              `json:"version"`
	PublishedAt string              `json:"publishedAt"`
	Connector   map[string]Artifact `json:"connector"`
	Skill       Artifact            `json:"skill"`
}

// Signature holds the signatures of a manifest.
type Signature struct {
	Signatures []struct {
		KeyID     string `json:"keyId"`
		Signature string `json:"sig"`
	} `json:"signatures"`
}

// Client downloads manifests and artifacts from BaseURL.
type Client struct {
	BaseURL string
	Keys    map[string]ed25519.PublicKey
	HTTP    *http.Client
}

// TrustedKeys returns the signing keys compiled into this build.
func TrustedKeys() (map[string]ed25519.PublicKey, error) {
	var strings map[string]string
	if err := json.Unmarshal([]byte(buildinfo.PublicKeys), &strings); err != nil {
		return nil, err
	}
	keys := map[string]ed25519.PublicKey{}
	for id, value := range strings {
		b, err := base64.StdEncoding.DecodeString(value)
		if err != nil || len(b) != ed25519.PublicKeySize {
			return nil, fmt.Errorf("invalid embedded release key")
		}
		keys[id] = b
	}
	return keys, nil
}

// Verify checks that raw is signed by one of keys and returns the manifest.
func Verify(raw, signature []byte, keys map[string]ed25519.PublicKey) (Manifest, error) {
	var envelope Signature
	if err := json.Unmarshal(signature, &envelope); err != nil {
		return Manifest{}, err
	}
	valid := false
	for _, sig := range envelope.Signatures {
		key, ok := keys[sig.KeyID]
		if !ok {
			continue
		}
		b, err := base64.StdEncoding.DecodeString(sig.Signature)
		if err == nil && ed25519.Verify(key, raw, b) {
			valid = true
			break
		}
	}
	if !valid {
		return Manifest{}, fmt.Errorf("release manifest signature is not trusted")
	}
	var manifest Manifest
	if err := json.Unmarshal(raw, &manifest); err != nil {
		return manifest, err
	}
	if manifest.Version == "" || len(manifest.Connector) == 0 {
		return manifest, fmt.Errorf("incomplete release manifest")
	}
	return manifest, nil
}
func (c Client) client() *http.Client {
	if c.HTTP != nil {
		return c.HTTP
	}
	return &http.Client{
		Timeout:       2 * time.Minute,
		CheckRedirect: func(req *http.Request, via []*http.Request) error { return http.ErrUseLastResponse },
	}
}
func (c Client) url(file string) (string, error) {
	u, err := url.Parse(file)
	if err != nil || u.IsAbs() || u.Host != "" || u.RawQuery != "" || u.Fragment != "" || strings.Contains(file, "\\") ||
		strings.HasPrefix(file, "/") ||
		path.Clean(file) != file ||
		strings.HasPrefix(file, "../") {
		return "", fmt.Errorf("artifact must use a safe relative path")
	}
	return strings.TrimRight(c.BaseURL, "/") + "/connector/" + file, nil
}
func (c Client) get(ctx context.Context, file string, max int64) ([]byte, error) {
	url, err := c.url(file)
	if err != nil {
		return nil, err
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, url, nil)
	if err != nil {
		return nil, err
	}
	response, err := c.client().Do(req)
	if err != nil {
		return nil, err
	}
	defer response.Body.Close()
	if response.StatusCode != 200 {
		return nil, fmt.Errorf("release download returned %d", response.StatusCode)
	}
	b, err := io.ReadAll(io.LimitReader(response.Body, max+1))
	if int64(len(b)) > max {
		return nil, fmt.Errorf("release response exceeds size limit")
	}
	return b, err
}

// Manifest downloads and verifies the current manifest.
func (c Client) Manifest(ctx context.Context) (Manifest, error) {
	manifest, _, _, err := c.SignedManifest(ctx)
	return manifest, err
}

// SignedManifest downloads and verifies the manifest and returns it with its raw bytes and signature.
func (c Client) SignedManifest(ctx context.Context) (Manifest, json.RawMessage, json.RawMessage, error) {
	raw, err := c.get(ctx, "manifest.json", 1<<20)
	if err != nil {
		return Manifest{}, nil, nil, err
	}
	signature, err := c.get(ctx, "manifest.json.sig", 65536)
	if err != nil {
		return Manifest{}, nil, nil, err
	}
	manifest, err := Verify(raw, signature, c.Keys)
	return manifest, raw, signature, err
}

// Download fetches a into destination and verifies its size and checksum.
func (c Client) Download(ctx context.Context, a Artifact, destination string) error {
	if a.Size < 1 || a.Size > 256<<20 || len(a.SHA256) != 64 {
		return fmt.Errorf("invalid artifact metadata")
	}
	url, err := c.url(a.File)
	if err != nil {
		return err
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, url, nil)
	if err != nil {
		return err
	}
	res, err := c.client().Do(req)
	if err != nil {
		return err
	}
	defer res.Body.Close()
	if res.StatusCode != 200 {
		return fmt.Errorf("artifact download failed")
	}
	if err = os.MkdirAll(filepath.Dir(destination), 0700); err != nil {
		return err
	}
	file, err := os.CreateTemp(filepath.Dir(destination), ".artifact-*")
	if err != nil {
		return err
	}
	defer os.Remove(file.Name())
	defer file.Close()
	hash := sha256.New()
	n, err := io.Copy(io.MultiWriter(file, hash), io.LimitReader(res.Body, a.Size+1))
	if err != nil || n != a.Size || hex.EncodeToString(hash.Sum(nil)) != a.SHA256 {
		return fmt.Errorf("artifact size or SHA-256 mismatch")
	}
	if err = file.Sync(); err != nil {
		return err
	}
	if err = file.Close(); err != nil {
		return err
	}
	if err = store.Secure(file.Name(), 0700); err != nil {
		return err
	}
	return os.Rename(file.Name(), destination)
}

// VerifyFile checks the size and checksum of the file at path against a.
func VerifyFile(path string, a Artifact) error {
	f, err := os.Open(path)
	if err != nil {
		return err
	}
	defer f.Close()
	hash := sha256.New()
	n, err := io.Copy(hash, io.LimitReader(f, a.Size+1))
	if err != nil || n != a.Size || hex.EncodeToString(hash.Sum(nil)) != a.SHA256 {
		return fmt.Errorf("installed binary does not match signed manifest")
	}
	return nil
}
