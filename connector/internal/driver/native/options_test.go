package native

import (
	"context"
	"errors"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"github.com/SPX-Riddle/duofolk/connector/internal/driver"
	"github.com/SPX-Riddle/duofolk/connector/internal/protocol"
)

// versionRuntime makes the test binary stand in for a runtime whose --version prints output, or
// fails when output is "fail". TestMain dispatches to versionFixture before test flag parsing.
func versionRuntime(t *testing.T, output string) {
	t.Helper()
	t.Setenv("DUOFOLK_VERSION_FIXTURE", output)
}

func versionFixture() {
	output := os.Getenv("DUOFOLK_VERSION_FIXTURE")
	if output == "fail" {
		os.Exit(3)
	}
	_, _ = os.Stdout.WriteString(output + "\n")
	os.Exit(0)
}

func TestProbeVersionDoesNotGateAnInstalledRuntime(t *testing.T) {
	exe, err := os.Executable()
	if err != nil {
		t.Fatal(err)
	}
	for output, want := range map[string]string{
		// Older than the version the catalog once required.
		"codex-cli 0.1.0": "0.1.0",
		"no version here": "",
		"fail":            "",
	} {
		versionRuntime(t, output)
		if version, err := ProbeVersion(context.Background(), "codex", exe); err != nil || version != want {
			t.Fatalf("%q: version=%q err=%v, want %q without an error", output, version, err, want)
		}
	}
}

func TestProbeVersionStillRejectsMissingExecutable(t *testing.T) {
	_, err := ProbeVersion(context.Background(), "codex", "/path/that/does/not/exist")
	if err == nil || !strings.Contains(err.Error(), "runtime executable could not be resolved") {
		t.Fatalf("missing executable should remain blocking: %v", err)
	}
}

// A runtime older than the version the catalog once required, or one whose version cannot be
// read, runs a whole turn: Start, OpenSession and Run, with the real version probe and login check.
func TestATurnRunsWhateverTheRuntimeVersion(t *testing.T) {
	for output, want := range map[string]string{"pi 0.0.1": "0.0.1", "pi (development build)": "", "fail": ""} {
		t.Run(output, func(t *testing.T) {
			versionRuntime(t, output)
			p, _ := piTestDriver(t)
			info, err := p.Start(context.Background())
			if err != nil || info.Version != want || !info.LoggedIn {
				t.Fatal(info, err)
			}
			s, err := p.OpenSession(context.Background(), "context", "full")
			if err != nil {
				t.Fatal(err)
			}
			out, err := s.Run(context.Background(), driver.Input{Message: "done"}, make(chan driver.Event, 8))
			if err != nil || out.Text != "done" {
				t.Fatal(out, err)
			}
		})
	}
}

// Without a version gate a runtime that is missing or logged out still fails to start.
func TestAMissingOrLoggedOutRuntimeStillFails(t *testing.T) {
	versionRuntime(t, "pi 1.0.0")
	p, _ := piTestDriver(t)
	p.Agent.Executable = filepath.Join(t.TempDir(), "missing-pi")
	if _, err := p.Start(context.Background()); !failedWith(err, "RUNTIME_NOT_FOUND") {
		t.Fatal(err)
	}
	p, _ = piTestDriver(t)
	p.Environment = append(p.Environment, "DUOFOLK_PI_FIXTURE_BEHAVIOR=logged-out")
	if _, err := p.Start(context.Background()); !failedWith(err, "RUNTIME_NOT_LOGGED_IN") {
		t.Fatal(err)
	}
}

func failedWith(err error, name string) bool {
	var failure *protocol.Error
	return errors.As(err, &failure) && failure.Name == name
}
