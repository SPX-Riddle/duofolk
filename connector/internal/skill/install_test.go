package skill

import (
	"archive/tar"
	"compress/gzip"
	"os"
	"path/filepath"
	"testing"
)

func archive(t *testing.T, entry string, kind byte) string {
	t.Helper()
	path := filepath.Join(t.TempDir(), "skill.tar.gz")
	file, err := os.Create(path)
	if err != nil {
		t.Fatal(err)
	}
	gz := gzip.NewWriter(file)
	writer := tar.NewWriter(gz)
	body := []byte("verified skill")
	size := int64(len(body))
	if kind != tar.TypeReg {
		size = 0
	}
	if err = writer.WriteHeader(&tar.Header{Name: entry, Mode: 0600, Size: size, Typeflag: kind, Linkname: "../escape"}); err != nil {
		t.Fatal(err)
	}
	if kind == tar.TypeReg {
		_, err = writer.Write(body)
		if err != nil {
			t.Fatal(err)
		}
	}
	if err = writer.Close(); err != nil {
		t.Fatal(err)
	}
	if err = gz.Close(); err != nil {
		t.Fatal(err)
	}
	if err = file.Close(); err != nil {
		t.Fatal(err)
	}
	return path
}
func TestInstallRejectsTraversalAndLinksWithoutReplacingExisting(t *testing.T) {
	for _, tc := range []struct {
		name string
		kind byte
	}{{"../escape", tar.TypeReg}, {"/escape", tar.TypeReg}, {"link", tar.TypeSymlink}, {"a\\b", tar.TypeReg}} {
		t.Run(tc.name, func(t *testing.T) {
			destination := filepath.Join(t.TempDir(), "duofolk")
			if err := os.MkdirAll(destination, 0700); err != nil {
				t.Fatal(err)
			}
			original := filepath.Join(destination, "SKILL.md")
			_ = os.WriteFile(original, []byte("old"), 0600)
			if err := Install(archive(t, tc.name, tc.kind), destination); err == nil {
				t.Fatal("unsafe archive accepted")
			}
			b, _ := os.ReadFile(original)
			if string(b) != "old" {
				t.Fatal("existing skill changed")
			}
		})
	}
}
func TestUserDirFollowsEachRuntime(t *testing.T) {
	home, err := os.UserHomeDir()
	if err != nil {
		t.Fatal(err)
	}
	none := func(string) string { return "" }
	expected := map[string]string{
		"codex":     filepath.Join(home, ".codex", "skills", Name),
		"claude":    filepath.Join(home, ".claude", "skills", Name),
		"pi":        filepath.Join(home, ".pi", "agent", "skills", Name),
		"opencode":  filepath.Join(home, ".config", "opencode", "skills", Name),
		"openclaw":  filepath.Join(home, ".openclaw", "skills", Name),
		"dsh":       filepath.Join(home, ".dsh", "skills", Name),
		"codebuddy": filepath.Join(home, ".codebuddy", "skills", Name),
		"qwen":      filepath.Join(home, ".qwen", "skills", Name),
		"copilot":   filepath.Join(home, ".copilot", "skills", Name),
		"kimi":      filepath.Join(home, ".kimi-code", "skills", Name),
		"kilo":      filepath.Join(home, ".kilo", "skills", Name),
		"goose":     filepath.Join(home, ".config", "goose", "skills", Name),
		"vibe":      filepath.Join(home, ".vibe", "skills", Name),
		"hermes":    filepath.Join(home, ".hermes", "skills", Name),
		"cursor":    filepath.Join(home, ".cursor", "skills", Name),
	}
	for runtime, want := range expected {
		if got, err := UserDir(runtime, none); err != nil || got != want {
			t.Fatal(runtime, got, err)
		}
	}
	// Cursor's config variables move its CLI config, not the skills it reads from the home directory.
	moved := func(key string) string {
		if key == "CURSOR_CONFIG_DIR" || key == "XDG_CONFIG_HOME" {
			return filepath.Join(home, "elsewhere")
		}
		return ""
	}
	if got, err := UserDir("cursor", moved); err != nil || got != expected["cursor"] {
		t.Fatal("cursor skill root moved", got, err)
	}
	custom := filepath.Join(t.TempDir(), "codex-home")
	got, err := UserDir("codex", func(key string) string {
		if key == "CODEX_HOME" {
			return custom
		}
		return ""
	})
	if err != nil || got != filepath.Join(custom, "skills", Name) {
		t.Fatal("CODEX_HOME ignored", got, err)
	}
	custom = filepath.Join(t.TempDir(), "codebuddy-config")
	got, err = UserDir("codebuddy", func(key string) string {
		if key == "CODEBUDDY_CONFIG_DIR" {
			return custom
		}
		return ""
	})
	if err != nil || got != filepath.Join(custom, "skills", Name) {
		t.Fatal("CODEBUDDY_CONFIG_DIR ignored", got, err)
	}
	custom = filepath.Join(t.TempDir(), "qwen-home")
	got, err = UserDir("qwen", func(key string) string {
		if key == "QWEN_HOME" {
			return custom
		}
		return ""
	})
	if err != nil || got != filepath.Join(custom, "skills", Name) {
		t.Fatal("QWEN_HOME ignored", got, err)
	}
	custom = filepath.Join(t.TempDir(), "copilot-home")
	got, err = UserDir("copilot", func(key string) string {
		if key == "COPILOT_HOME" {
			return custom
		}
		return ""
	})
	if err != nil || got != filepath.Join(custom, "skills", Name) {
		t.Fatal("COPILOT_HOME ignored", got, err)
	}
	for _, c := range []struct {
		runtime, variable string
		sub               []string
	}{
		{"goose", "XDG_CONFIG_HOME", []string{"goose", "skills"}},
		{"vibe", "VIBE_HOME", []string{"skills"}},
		{"hermes", "HERMES_HOME", []string{"skills"}},
	} {
		custom = filepath.Join(t.TempDir(), c.runtime+"-home")
		got, err = UserDir(c.runtime, func(key string) string {
			if key == c.variable {
				return custom
			}
			return ""
		})
		want := filepath.Join(append(append([]string{custom}, c.sub...), Name)...)
		if err != nil || got != want {
			t.Fatal(c.variable, "ignored", got, err)
		}
	}
}
func TestTemporarilyRestoresInstalledSkill(t *testing.T) {
	root := t.TempDir()
	source, destination := filepath.Join(root, "staged"), filepath.Join(root, "skills", Name)
	for dir, content := range map[string]string{source: "staged", destination: "installed"} {
		if err := os.MkdirAll(dir, 0700); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(filepath.Join(dir, "SKILL.md"), []byte(content), 0600); err != nil {
			t.Fatal(err)
		}
	}
	restore, err := Temporarily(source, destination)
	if err != nil {
		t.Fatal(err)
	}
	if b, _ := os.ReadFile(filepath.Join(destination, "SKILL.md")); string(b) != "staged" {
		t.Fatal("staged skill not visible", string(b))
	}
	if err = restore(); err != nil {
		t.Fatal(err)
	}
	if b, _ := os.ReadFile(filepath.Join(destination, "SKILL.md")); string(b) != "installed" {
		t.Fatal("installed skill not restored", string(b))
	}
}
