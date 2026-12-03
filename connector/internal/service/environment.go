// Package service installs and controls the connector in the OS service manager.
package service

import (
	"encoding/json"
	"os"
	"path/filepath"

	"github.com/SPX-Riddle/duofolk/connector/internal/store"
)

// SaveEnvironment records the environment the service needs, so it can be restored later.
func (m Manager) SaveEnvironment() error {
	b, err := json.Marshal(m.Environment)
	if err != nil {
		return err
	}
	return store.AtomicWrite(filepath.Join(m.Home, "run", "service-environment.json"), b, 0600)
}

// RestoreEnvironment loads the environment saved by SaveEnvironment into the process.
func RestoreEnvironment(home string) error {
	b, err := os.ReadFile(filepath.Join(home, "run", "service-environment.json"))
	if os.IsNotExist(err) {
		return nil
	}
	if err != nil {
		return err
	}
	var env map[string]string
	if err = json.Unmarshal(b, &env); err != nil {
		return err
	}
	for _, key := range []string{"HOME", "PATH"} {
		if value := env[key]; value != "" {
			if err = os.Setenv(key, value); err != nil {
				return err
			}
		}
	}
	return nil
}

// SavedPATH is the PATH recorded for the installed service, if any.
func SavedPATH(home string) (string, bool) {
	b, err := os.ReadFile(filepath.Join(home, "run", "service-environment.json"))
	if err != nil {
		return "", false
	}
	var env map[string]string
	if json.Unmarshal(b, &env) != nil || env["PATH"] == "" {
		return "", false
	}
	return env["PATH"], true
}
