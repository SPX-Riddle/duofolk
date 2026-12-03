// Package config reads and writes the configuration under the data directory.
package config

import (
	"context"
	"crypto/rand"
	"encoding/hex"
	"errors"
	"fmt"
	"net/url"
	"os"
	"path/filepath"
	"runtime"
	"strings"
	"time"

	"github.com/SPX-Riddle/duofolk/connector/internal/catalog"
	"github.com/SPX-Riddle/duofolk/connector/internal/protocol"
	"github.com/SPX-Riddle/duofolk/connector/internal/store"
	"github.com/pelletier/go-toml/v2"
)

// Config is the instance-wide configuration in config.toml.
type Config struct {
	BaseURL    string `toml:"base_url"    json:"baseUrl"`
	InstallID  string `toml:"install_id"  json:"installId"`
	AutoUpdate bool   `toml:"auto_update" json:"autoUpdate"`
}

// Agent is the local configuration of one Agent.
type Agent struct {
	ID      string `toml:"id"               json:"id"`
	Runtime string `toml:"runtime"          json:"runtime"`
	Driver  string `toml:"driver,omitempty" json:"driver,omitempty"`
	// RuntimeDir is where the runtime CLI resolved in the Agent's own environment during connect.
	RuntimeDir string `toml:"runtime_dir"      json:"runtimeDir"`
	// SkillDir is the platform skill inside the runtime's user-level skill directory.
	SkillDir string `toml:"skill_dir"        json:"skillDir"`
	Workdir  string `toml:"workdir"          json:"workdir"`
	// Executable is resolved by name on every load, so runtime upgrades and moves are picked up.
	Executable string `toml:"-"                json:"executable,omitempty"`
}

// Home returns the data directory.
func Home() (string, error) {
	if path := os.Getenv("DUOFOLK_HOME"); path != "" {
		return filepath.Abs(path)
	}
	if runtime.GOOS == "windows" {
		if path := os.Getenv("LOCALAPPDATA"); path != "" {
			return filepath.Join(path, "duofolk"), nil
		}
	}
	home, err := os.UserHomeDir()
	return filepath.Join(home, ".duofolk"), err
}

// ID returns a random 128-bit identifier as 32 hex digits.
func ID() string {
	b := make([]byte, 16)
	// crypto/rand.Read never returns an error since Go 1.24; it crashes the program instead.
	_, _ = rand.Read(b)
	return hex.EncodeToString(b)
}

// UUID returns a random version 4 UUID.
func UUID() string {
	s := ID()
	return s[:8] + "-" + s[8:12] + "-4" + s[13:16] + "-a" + s[17:20] + "-" + s[20:]
}

// ValidateURL checks that raw is an absolute HTTP(S) instance URL and returns it without a trailing
// slash.
func ValidateURL(raw string) (string, error) {
	u, err := url.Parse(raw)
	if err != nil || u.Host == "" || u.User != nil || u.RawQuery != "" || u.Fragment != "" || (u.Scheme != "http" && u.Scheme != "https") {
		return "", protocol.Fail("INVALID_ARGUMENT", "base_url must be an absolute HTTP(S) instance URL without credentials or query")
	}
	return strings.TrimRight(u.String(), "/"), nil
}

// Load reads config.toml from home.
func Load(home string) (Config, error) {
	var c Config
	err := read(filepath.Join(home, "config.toml"), &c)
	if err != nil {
		return c, err
	}
	c.BaseURL, err = ValidateURL(c.BaseURL)
	if err != nil {
		return c, err
	}
	if c.InstallID == "" {
		return c, fmt.Errorf("config.toml: install_id is required")
	}
	return c, nil
}

// Initialize loads the configuration of home, or creates it for the instance at base when there is
// none.
func Initialize(home, base string) (Config, error) {
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	release, err := store.Lock(ctx, filepath.Join(home, "run", "configuration.lock"))
	if err != nil {
		return Config{}, err
	}
	defer release()
	c, err := Load(home)
	if err == nil {
		if base != "" {
			value, e := ValidateURL(base)
			if e != nil {
				return c, e
			}
			if c.BaseURL != value {
				return c, protocol.Fail("INVALID_ARGUMENT", "this data directory already belongs to a different instance")
			}
		}
		return c, nil
	}
	if !errors.Is(err, os.ErrNotExist) {
		return c, err
	}
	base, err = ValidateURL(base)
	if err != nil {
		return c, err
	}
	c = Config{base, ID(), true}
	return c, Save(home, c)
}

// Save writes the configuration to home.
func Save(home string, c Config) error { return write(filepath.Join(home, "config.toml"), c) }

// AgentDir returns the directory of the Agent with the given ID.
func AgentDir(home, id string) (string, error) {
	if id == "" || strings.Trim(id, "0123456789") != "" {
		return "", protocol.Fail("INVALID_ARGUMENT", "invalid agent ID")
	}
	return filepath.Join(home, "agents", id), nil
}

// Validate checks the fields of the Agent.
func (a Agent) Validate() error {
	if _, err := AgentDir("", a.ID); err != nil {
		return err
	}
	if _, ok := catalog.Lookup(a.Runtime); !ok {
		return fmt.Errorf("agent.toml: unsupported runtime")
	}
	for _, path := range []string{a.RuntimeDir, a.SkillDir, a.Workdir} {
		if !filepath.IsAbs(path) {
			return fmt.Errorf("agent.toml: runtime_dir, skill_dir and workdir must be absolute")
		}
	}
	return nil
}

// LoadAgent reads the configuration of one Agent.
func LoadAgent(home, id string) (Agent, error) {
	dir, err := AgentDir(home, id)
	if err != nil {
		return Agent{}, err
	}
	var a Agent
	err = read(filepath.Join(dir, "agent.toml"), &a)
	if err != nil {
		return a, err
	}
	if a.ID != id {
		return a, fmt.Errorf("agent.toml: id does not match directory")
	}
	if err = a.Validate(); err != nil {
		return a, err
	}
	if a.Driver == "fake" {
		a.Executable, err = os.Executable()
		return a, err
	}
	a.Executable, _ = a.Resolve(os.Getenv("PATH"))
	return a, nil
}

// SaveAgent writes the configuration of a.
func SaveAgent(home string, a Agent) error {
	if err := a.Validate(); err != nil {
		return err
	}
	dir, _ := AgentDir(home, a.ID)
	return write(filepath.Join(dir, "agent.toml"), a)
}

// Resolve finds the runtime CLI by its command names in pathEnv followed by the recorded runtime directory.
func (a Agent) Resolve(pathEnv string) (string, error) {
	r, ok := catalog.Lookup(a.Runtime)
	if !ok {
		return "", fmt.Errorf("unsupported runtime")
	}
	search := RuntimePath(pathEnv, a.RuntimeDir)
	return r.Find(func(name string) (string, error) { return LookPath(search, name) })
}

// Agents lists every configured Agent.
func Agents(home string) ([]Agent, error) {
	entries, err := os.ReadDir(filepath.Join(home, "agents"))
	if errors.Is(err, os.ErrNotExist) {
		return []Agent{}, nil
	}
	if err != nil {
		return nil, err
	}
	out := []Agent{}
	for _, entry := range entries {
		if !entry.IsDir() {
			continue
		}
		a, err := LoadAgent(home, entry.Name())
		if err != nil {
			return nil, err
		}
		out = append(out, a)
	}
	return out, nil
}

// Credential reads the token from context.env, the only local copy of the Agent credential.
func Credential(home, id string) (string, error) {
	dir, err := AgentDir(home, id)
	if err != nil {
		return "", err
	}
	b, err := os.ReadFile(filepath.Join(dir, "context.env"))
	if err != nil {
		return "", err
	}
	for _, line := range strings.Split(string(b), "\n") {
		if value, ok := strings.CutPrefix(line, "DUOFOLK_AGENT_TOKEN="); ok {
			value = strings.Trim(strings.TrimSpace(value), "'")
			if strings.HasPrefix(value, protocol.AgentTokenPrefix) {
				return value, nil
			}
		}
	}
	return "", protocol.Fail("CREDENTIAL_INVALID", "invalid local Agent credential")
}

// SaveCredential writes the shell-quoted variables the skill reads when the runtime does not pass them through.
func SaveCredential(home string, c Config, id, token string) error {
	dir, err := AgentDir(home, id)
	if err != nil {
		return err
	}
	if !strings.HasPrefix(token, protocol.AgentTokenPrefix) || strings.ContainsAny(token, "'\n") {
		return protocol.Fail("CREDENTIAL_INVALID", "invalid Agent credential")
	}
	quote := func(s string) string { return "'" + strings.ReplaceAll(s, "'", "'\"'\"'") + "'" }
	text := "DUOFOLK_BASE_URL=" + quote(c.BaseURL) + "\nDUOFOLK_AGENT_ID=" + quote(id) + "\nDUOFOLK_AGENT_TOKEN=" + quote(token) + "\n"
	return store.AtomicWrite(filepath.Join(dir, "context.env"), []byte(text), 0600)
}

// Environment returns the environment for the Agent runtime: the current one plus the Duofolk
// variables.
func Environment(c Config, a Agent, token string) []string {
	vars := map[string]string{
		"DUOFOLK_BASE_URL":    c.BaseURL,
		"DUOFOLK_AGENT_ID":    a.ID,
		"DUOFOLK_AGENT_TOKEN": token,
		"PATH":                RuntimePath(os.Getenv("PATH"), a.RuntimeDir),
	}
	out := []string{}
	for _, entry := range os.Environ() {
		key, _, _ := strings.Cut(entry, "=")
		if _, exists := vars[envKey(key)]; !exists {
			out = append(out, entry)
		}
	}
	for key, value := range vars {
		out = append(out, key+"="+value)
	}
	return out
}

// envKey folds Windows' case-insensitive variable names such as Path.
func envKey(key string) string {
	if runtime.GOOS == "windows" {
		return strings.ToUpper(key)
	}
	return key
}
func read(path string, value any) error {
	b, err := os.ReadFile(path)
	if err != nil {
		return err
	}
	if err = toml.Unmarshal(b, value); err != nil {
		return fmt.Errorf("%s: invalid TOML: %w", filepath.Base(path), err)
	}
	return nil
}
func write(path string, value any) error {
	b, err := toml.Marshal(value)
	if err != nil {
		return err
	}
	return store.AtomicWrite(path, b, 0600)
}
