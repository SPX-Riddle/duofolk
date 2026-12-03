package native

import (
	"encoding/json"
	"os"
	"path/filepath"

	"github.com/SPX-Riddle/duofolk/connector/internal/protocol"
	"github.com/SPX-Riddle/duofolk/connector/internal/store"
)

// DSH has no ACP permission switch; its sandbox is fixed at launch by a private patch file.
func dshPatch(mode, workdir string) ([]byte, error) {
	sandbox, approval := "read-only", "ask"
	if mode == "full" {
		sandbox, approval = "danger-full-access", "never"
	} else if mode != "restricted" {
		return nil, protocol.Fail("UNSUPPORTED_RUNTIME", "invalid DSH run mode")
	}
	// JSON is also YAML. Structured encoding keeps paths inert in patch files.
	return json.Marshal([]map[string]any{
		{"id": "sandbox-policy", "config": map[string]any{"mode": sandbox, "workspaceRoot": workdir}},
		{"id": "approval", "config": map[string]any{"policy": approval}},
	})
}

func dshLaunch(mode, workdir string) (args []string, cleanup func(), err error) {
	data, err := dshPatch(mode, workdir)
	if err != nil {
		return nil, nil, err
	}
	dir, err := os.MkdirTemp("", "duofolk-dsh-")
	if err != nil {
		return nil, nil, err
	}
	cleanup = func() { _ = os.RemoveAll(dir) }
	path := filepath.Join(dir, "policy.patch.yml")
	if err = store.AtomicWrite(path, data, 0600); err != nil {
		cleanup()
		return nil, nil, err
	}
	return []string{"--patch", path}, cleanup, nil
}
