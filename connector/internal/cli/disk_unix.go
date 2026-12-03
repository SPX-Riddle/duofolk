//go:build !windows

package cli

import "golang.org/x/sys/unix"

func diskAvailable(path string) (uint64, error) {
	var stat unix.Statfs_t
	err := unix.Statfs(path, &stat)
	return stat.Bavail * uint64(stat.Bsize), err
}
