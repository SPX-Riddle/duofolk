package skill

import (
	"fmt"
	"os"
	"path/filepath"

	"github.com/SPX-Riddle/duofolk/connector/internal/catalog"
)

// Name is the directory name of the platform skill inside each runtime's skill root.
const Name = "duofolk"

// UserDir returns where runtime loads user-level skills from, honoring the same
// environment overrides the runtime itself reads. getenv is the Agent's environment.
func UserDir(runtime string, getenv func(string) string) (string, error) {
	r, ok := catalog.Lookup(runtime)
	if !ok {
		return "", fmt.Errorf("unsupported runtime %q", runtime)
	}
	home, err := os.UserHomeDir()
	if err != nil {
		return "", err
	}
	dir := r.SkillRoot
	root := filepath.Join(append([]string{home}, dir.Default...)...)
	if value := getenv(dir.Variable); value != "" && filepath.IsAbs(value) {
		root = value
	}
	return filepath.Join(append(append([]string{root}, dir.Sub...), Name)...), nil
}
