//go:build !windows

package store

import "os"

// Secure sets the permissions of path.
func Secure(path string, perm os.FileMode) error { return os.Chmod(path, perm) }
