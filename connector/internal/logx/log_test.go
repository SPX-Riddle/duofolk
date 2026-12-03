package logx

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestRedactsPlatformCredentialsAndExpiresOldLogs(t *testing.T) {
	root := t.TempDir()
	w := &Writer{Directory: root, Prefix: "agent-", Secrets: []string{"custom-secret"}}
	input := "dfa_fixture dfc_fixture dft_fixture custom-secret harmless"
	if _, err := w.Write([]byte(input)); err != nil {
		t.Fatal(err)
	}
	files, _ := filepath.Glob(filepath.Join(root, "*.log"))
	data, err := os.ReadFile(files[0])
	if err != nil || strings.Contains(string(data), "fixture") || strings.Contains(string(data), "custom-secret") ||
		!strings.Contains(string(data), "harmless") {
		t.Fatal(string(data), err)
	}
	old := filepath.Join(root, "agent-2020-01-01.log")
	if err = os.WriteFile(old, []byte("old"), 0600); err != nil {
		t.Fatal(err)
	}
	if err = w.Clean(time.Now()); err != nil {
		t.Fatal(err)
	}
	if _, err = os.Stat(old); !os.IsNotExist(err) {
		t.Fatal("old log retained")
	}
}
