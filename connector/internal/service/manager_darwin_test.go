package service

import (
	"context"
	"encoding/xml"
	"errors"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/SPX-Riddle/duofolk/connector/internal/config"
	"github.com/SPX-Riddle/duofolk/connector/internal/control"
)

func TestLaunchAgentCapturesEnvironmentAndEscapesPaths(t *testing.T) {
	home := t.TempDir()
	m := Manager{
		Home:        filepath.Join(home, "data"),
		Executable:  "/some folder/agent & tools",
		Environment: map[string]string{"HOME": home, "PATH": "/a & b:/bin", "DUOFOLK_HOME": filepath.Join(home, "data")},
	}
	if err := m.Install(context.Background()); err != nil {
		t.Fatal(err)
	}
	raw, err := os.ReadFile(m.path())
	if err != nil {
		t.Fatal(err)
	}
	decoder := xml.NewDecoder(strings.NewReader(string(raw)))
	for {
		_, err = decoder.Token()
		if err == io.EOF {
			break
		}
		if err != nil {
			t.Fatal(err)
		}
	}
	for _, value := range []string{"RunAtLoad", "SuccessfulExit", "ThrottleInterval", "HOME", "PATH", "DUOFOLK_HOME", "agent &amp; tools"} {
		if !strings.Contains(string(raw), value) {
			t.Fatal(value)
		}
	}
}

func TestLaunchAgentRealLifecycle(t *testing.T) {
	executable := os.Getenv("DUOFOLK_TEST_SERVICE_BINARY")
	if executable == "" {
		t.Skip("opt-in launchd lifecycle test requires a built connector")
	}
	// macOS sockaddr_un paths are short; Go's full test name exceeds that
	// limit before the control socket suffix is appended.
	root, err := os.MkdirTemp("", "df-service-")
	if err != nil {
		t.Fatal(err)
	}
	defer os.RemoveAll(root)
	home := filepath.Join(root, "data")
	if _, err := config.Initialize(home, "https://example.invalid"); err != nil {
		t.Fatal(err)
	}
	m := Manager{
		Label: "org.duofolk.connector.test-" + config.ID(), Home: home, Executable: executable,
		Environment: map[string]string{"HOME": root, "PATH": os.Getenv("PATH"), "DUOFOLK_HOME": home},
	}
	ctx, cancel := context.WithTimeout(context.Background(), 45*time.Second)
	defer cancel()
	t.Cleanup(func() {
		cleanup, stop := context.WithTimeout(context.Background(), 10*time.Second)
		defer stop()
		if err := m.Uninstall(cleanup); err != nil {
			t.Error(err)
		}
	})
	if err := m.Install(ctx); err != nil {
		t.Fatal(err)
	}
	for _, action := range []func(context.Context) error{m.Start, m.Restart} {
		if err := action(ctx); err != nil {
			t.Fatal(err)
		}
		for {
			var status struct{ State string }
			if control.Call(ctx, home, control.Request{Action: "status"}, &status) == nil && status.State == "running" {
				break
			}
			select {
			case <-ctx.Done():
				state, _ := exec.Command("launchctl", "print", domain()+"/"+m.label()).CombinedOutput()
				t.Log(string(state))
				logs, _ := filepath.Glob(filepath.Join(home, "logs", "*.log"))
				for _, path := range logs {
					data, _ := os.ReadFile(path)
					t.Log(string(data))
				}
				t.Fatal("launchd service did not become reachable")
			case <-time.After(100 * time.Millisecond):
			}
		}
	}
	if err := m.Stop(ctx); err != nil {
		t.Fatal(err)
	}
	if err := m.Uninstall(ctx); err != nil {
		t.Fatal(err)
	}
	if _, err := os.Stat(m.path()); !os.IsNotExist(err) {
		t.Fatal("service definition was not removed")
	}
}

func TestLaunchAgentRestartWaitsForBootoutRemoval(t *testing.T) {
	removing, bootstraps := 0, 0
	m := Manager{Environment: map[string]string{"HOME": t.TempDir()}}
	m.Run = func(_ context.Context, _ string, args ...string) error {
		switch args[0] {
		case "bootout":
			removing = 3
		case "print":
			if removing > 0 {
				removing--
				if removing == 0 {
					return errors.New("service no longer registered")
				}
			} else if bootstraps == 0 {
				// The initial print belongs to Stop; subsequent probes follow
				// the asynchronous bootout transition.
				bootstraps = -1
			} else if bootstraps == -1 {
				return errors.New("service not registered")
			}
		case "bootstrap":
			bootstraps = 1
		}
		return nil
	}
	if err := m.Restart(context.Background()); err != nil || bootstraps != 1 || removing != 0 {
		t.Fatal("restart returned without installing a new service", err, bootstraps, removing)
	}
}

func TestLaunchAgentCleanupJobUnregistersCompletedJob(t *testing.T) {
	home := t.TempDir()
	m := Manager{Environment: map[string]string{"HOME": home}}
	plist := filepath.Join(home, "Library", "LaunchAgents", "org.duofolk.connector.job-1.plist")
	if err := os.MkdirAll(filepath.Dir(plist), 0700); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(plist, []byte("job"), 0600); err != nil {
		t.Fatal(err)
	}
	var calls []string
	m.Run = func(_ context.Context, _ string, args ...string) error {
		if _, err := os.Stat(plist); !os.IsNotExist(err) {
			t.Fatal("job definition must be removed before launchd may terminate the job")
		}
		calls = append(calls, strings.Join(args, " "))
		return nil
	}
	if err := m.CleanupJob(context.Background(), "job-1"); err != nil {
		t.Fatal(err)
	}
	target := domain() + "/org.duofolk.connector.job-1"
	if len(calls) != 2 || calls[0] != "print "+target || calls[1] != "bootout "+target {
		t.Fatal(calls)
	}
}

func TestLaunchAgentCleanupJobSkipsUnloadedJob(t *testing.T) {
	m := Manager{Environment: map[string]string{"HOME": t.TempDir()}}
	m.Run = func(_ context.Context, _ string, args ...string) error {
		if args[0] != "print" {
			t.Fatal("unexpected launchctl", args)
		}
		return errors.New("not registered")
	}
	if err := m.CleanupJob(context.Background(), "job-1"); err != nil {
		t.Fatal(err)
	}
}
