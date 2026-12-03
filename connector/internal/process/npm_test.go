package process

import (
	"os"
	"path/filepath"
	"testing"
)

func TestNPMEntryPointAvoidsCommandShell(t *testing.T) {
	root := t.TempDir()
	dir := filepath.Join(root, "node_modules", "@test", "runtime")
	if err := os.MkdirAll(dir, 0700); err != nil {
		t.Fatal(err)
	}
	for path, data := range map[string]string{filepath.Join(dir, "package.json"): `{"name":"@test/runtime","bin":{"runtime":"cli.js"}}`, filepath.Join(dir, "cli.js"): "", filepath.Join(root, "node.exe"): ""} {
		if err := os.WriteFile(path, []byte(data), 0600); err != nil {
			t.Fatal(err)
		}
	}
	prompt := "a & echo unsafe\nsecond line"
	exe, args, err := ResolveNPMShim(filepath.Join(root, "runtime.cmd"), []string{"--prompt", prompt})
	if err != nil || exe != filepath.Join(root, "node.exe") || len(args) != 3 || args[2] != prompt {
		t.Fatal(exe, args, err)
	}
}
