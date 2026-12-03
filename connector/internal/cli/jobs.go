package cli

import (
	"context"
	"encoding/hex"
	"errors"
	"os"
	"path/filepath"
	"runtime"
	"strings"
	"time"

	"github.com/SPX-Riddle/duofolk/connector/internal/service"
)

// A maintenance job finishes within minutes (update health checks wait at most five, rollback one).
const jobLifetime = 30 * time.Minute

var errJobRunning = errors.New("another maintenance job is running")

func helperName() string {
	if runtime.GOOS == "windows" {
		return "duofolk-maintenance.exe"
	}
	return "duofolk-maintenance"
}

// sweepJobs removes the directories and service registrations of finished or abandoned maintenance
// jobs under home/update and reports whether a job is still running. A job's helper deletes its own
// directory when it ends, so a directory left behind is from a job that failed to start or crashed.
func sweepJobs(ctx context.Context, manager service.Manager, home string, now time.Time) (bool, error) {
	root := filepath.Join(home, "update")
	entries, err := os.ReadDir(root)
	if os.IsNotExist(err) {
		return false, nil
	}
	if err != nil {
		return false, err
	}
	running := false
	for _, entry := range entries {
		id := entry.Name()
		if !entry.IsDir() || !jobID(id) {
			continue
		}
		dir := filepath.Join(root, id)
		info, err := os.Stat(filepath.Join(dir, helperName()))
		if err == nil && now.Sub(info.ModTime()) < jobLifetime {
			running = true
			continue
		}
		// Best effort: the registration may already be gone, and a Windows helper cannot delete its
		// own directory while it runs, so the next sweep retries.
		_ = manager.CleanupJob(ctx, id)
		_ = os.RemoveAll(dir)
	}
	return running, nil
}

// jobID reports whether name has the form of config.ID, the only names maintenance jobs use.
func jobID(name string) bool {
	b, err := hex.DecodeString(name)
	return err == nil && len(b) == 16 && strings.ToLower(name) == name
}

// removeOwnJobDir deletes the directory that holds the running helper, if it is a job directory.
func removeOwnJobDir(executable, jobID string) {
	dir := filepath.Dir(executable)
	base := filepath.Base(dir)
	if filepath.Base(executable) != helperName() || (base != jobID && !strings.HasPrefix(base, "duofolk-uninstall-")) {
		return
	}
	_ = os.RemoveAll(dir)
}
