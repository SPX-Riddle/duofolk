package cli

import (
	"context"
	"errors"
	"os"
	"path/filepath"
	"runtime"
	"strings"
	"testing"
	"time"

	"github.com/SPX-Riddle/duofolk/connector/internal/service"
)

func testManager(t *testing.T, home string, run func(string, ...string) error) service.Manager {
	t.Helper()
	exe := filepath.Join(t.TempDir(), "duofolk")
	if err := os.WriteFile(exe, []byte("binary"), 0700); err != nil {
		t.Fatal(err)
	}
	return service.Manager{
		Home:        home,
		Executable:  exe,
		Environment: map[string]string{"HOME": t.TempDir(), "PATH": "/usr/bin", "DUOFOLK_HOME": home},
		Run:         func(_ context.Context, name string, args ...string) error { return run(name, args...) },
	}
}

func writeJob(t *testing.T, home, id string, helper bool, age time.Duration) string {
	t.Helper()
	dir := filepath.Join(home, "update", id)
	if err := os.MkdirAll(dir, 0700); err != nil {
		t.Fatal(err)
	}
	if helper {
		path := filepath.Join(dir, helperName())
		if err := os.WriteFile(path, []byte("binary"), 0700); err != nil {
			t.Fatal(err)
		}
		stamp := time.Now().Add(-age)
		if err := os.Chtimes(path, stamp, stamp); err != nil {
			t.Fatal(err)
		}
	}
	return dir
}

func TestSweepRemovesFinishedAndAbandonedJobsOnly(t *testing.T) {
	home := t.TempDir()
	running := writeJob(t, home, strings.Repeat("a", 32), true, time.Minute)
	finished := writeJob(t, home, strings.Repeat("b", 32), false, 0)
	abandoned := writeJob(t, home, strings.Repeat("c", 32), true, time.Hour)
	other := writeJob(t, home, "candidate-files", false, 0)
	m := testManager(t, home, func(string, ...string) error { return errors.New("no such job") })
	busy, err := sweepJobs(context.Background(), m, home, time.Now())
	if err != nil || !busy {
		t.Fatal("a recent helper is a running job", busy, err)
	}
	for dir, kept := range map[string]bool{running: true, finished: false, abandoned: false, other: true} {
		if _, err := os.Stat(dir); (err == nil) != kept {
			t.Fatal(dir, "kept:", err == nil)
		}
	}
}

func TestRepeatedUpdateWhileOneRunsStartsNoSecondJob(t *testing.T) {
	home := t.TempDir()
	writeJob(t, home, strings.Repeat("a", 32), true, time.Minute)
	m := testManager(t, home, func(name string, args ...string) error {
		t.Fatal("unexpected command", name, args)
		return nil
	})
	if err := startJob(context.Background(), m, home, "update"); err != nil {
		t.Fatal(err)
	}
	if err := startJob(context.Background(), m, home, "service-restart"); !errors.Is(err, errJobRunning) {
		t.Fatal("another action must wait for the running job", err)
	}
}

func TestJobThatFailsToStartLeavesNothingBehind(t *testing.T) {
	home := t.TempDir()
	m := testManager(t, home, func(string, ...string) error { return errors.New("bootstrap failed") })
	if err := startJob(context.Background(), m, home, "update"); err == nil {
		t.Fatal("the start failure must be reported")
	}
	entries, _ := os.ReadDir(filepath.Join(home, "update"))
	if len(entries) != 0 {
		t.Fatal("helper copy left behind", entries)
	}
	if runtime.GOOS == "darwin" {
		plists, _ := filepath.Glob(filepath.Join(m.Environment["HOME"], "Library", "LaunchAgents", "*.plist"))
		if len(plists) != 0 {
			t.Fatal("job registration left behind", plists)
		}
	}
}

func TestHelperRemovesOnlyItsOwnJobDirectory(t *testing.T) {
	home := t.TempDir()
	id := strings.Repeat("d", 32)
	dir := writeJob(t, home, id, true, 0)
	removeOwnJobDir(filepath.Join(home, "update", "duofolk"), id)
	removeOwnJobDir(filepath.Join(dir, helperName()), strings.Repeat("e", 32))
	if _, err := os.Stat(dir); err != nil {
		t.Fatal("a directory that is not the job's own must stay")
	}
	removeOwnJobDir(filepath.Join(dir, helperName()), id)
	if _, err := os.Stat(dir); !os.IsNotExist(err) {
		t.Fatal("the job directory must be removed")
	}
}
