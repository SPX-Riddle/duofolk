package skill

import (
	"fmt"
	"io/fs"
	"os"
	"path/filepath"
)

// Temporarily places the skill tree at source into destination for live runtime
// checks. An existing installation is moved aside and put back by restore.
func Temporarily(source, destination string) (restore func() error, err error) {
	if err = os.MkdirAll(filepath.Dir(destination), 0700); err != nil {
		return nil, err
	}
	backup := ""
	if _, err = os.Lstat(destination); err == nil {
		backup, err = os.MkdirTemp(filepath.Dir(destination), "."+filepath.Base(destination)+"-backup-*")
		if err != nil {
			return nil, err
		}
		if err = os.Remove(backup); err != nil {
			return nil, err
		}
		if err = os.Rename(destination, backup); err != nil {
			return nil, err
		}
	}
	restore = func() error {
		if err := os.RemoveAll(destination); err != nil {
			return err
		}
		if backup == "" {
			return nil
		}
		return os.Rename(backup, destination)
	}
	err = filepath.WalkDir(source, func(path string, entry fs.DirEntry, err error) error {
		if err != nil {
			return err
		}
		relative, err := filepath.Rel(source, path)
		if err != nil {
			return err
		}
		target := filepath.Join(destination, relative)
		if entry.IsDir() {
			return os.MkdirAll(target, 0700)
		}
		if !entry.Type().IsRegular() {
			return fmt.Errorf("skill contains a non-regular file")
		}
		b, err := os.ReadFile(path)
		if err != nil {
			return err
		}
		return os.WriteFile(target, b, 0600)
	})
	if err != nil {
		_ = restore()
		return nil, err
	}
	return restore, nil
}
