package skillcheck

import (
	"encoding/json"
	"os"
	"path/filepath"
	"testing"
)

func TestRejectUnsafeFixtureBeforeStartingRuntime(t *testing.T) {
	root := t.TempDir()
	for _, fixture := range []Fixture{
		{Workdir: "relative", SkillDir: root, ContextKey: "test", Message: "do nothing"},
		{Workdir: root, SkillDir: "relative", ContextKey: "test", Message: "do nothing"},
		{Workdir: root, SkillDir: root, Message: "do nothing"},
	} {
		data, err := json.Marshal(fixture)
		if err != nil {
			t.Fatal(err)
		}
		input := filepath.Join(root, "fixture.json")
		if err := os.WriteFile(input, data, 0600); err != nil {
			t.Fatal(err)
		}
		output := filepath.Join(root, "result.json")
		if err := Run("runtime-must-not-start", input, output); err == nil {
			t.Fatal("unsafe fixture accepted")
		}
		if _, err := os.Stat(output); !os.IsNotExist(err) {
			t.Fatal("invalid fixture created an output")
		}
	}
}
