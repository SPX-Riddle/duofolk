package service

import (
	"context"
	"fmt"
	"os"
	"os/exec"
)

// Manager installs and controls the connector service in the OS service manager.
type Manager struct {
	Label            string
	Home, Executable string
	Environment      map[string]string
	Run              func(context.Context, string, ...string) error
}

// New returns a Manager for the data directory home and the running executable.
func New(home string) (Manager, error) {
	exe, err := os.Executable()
	if err != nil {
		return Manager{}, err
	}
	return Manager{
		Home:        home,
		Executable:  exe,
		Environment: map[string]string{"PATH": os.Getenv("PATH"), "HOME": os.Getenv("HOME"), "DUOFOLK_HOME": home},
	}, nil
}
func (m Manager) command(ctx context.Context, name string, args ...string) error {
	if m.Run != nil {
		return m.Run(ctx, name, args...)
	}
	cmd := exec.CommandContext(ctx, name, args...)
	if err := cmd.Run(); err != nil {
		return fmt.Errorf("%s failed: %w", name, err)
	}
	return nil
}
