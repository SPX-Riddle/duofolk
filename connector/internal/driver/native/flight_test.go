package native

import (
	"context"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/SPX-Riddle/duofolk/connector/internal/config"
	"github.com/SPX-Riddle/duofolk/connector/internal/protocol"
)

// claudeAuthFixture is a Claude CLI: --version prints a version, and auth status reports
// DUOFOLK_CLAUDE_AUTH_FIXTURE ("in" or "out"). Each auth status appends to the call log; the first
// one waits until DUOFOLK_CLAUDE_AUTH_GATE exists, as a slow check would.
func claudeAuthFixture() {
	if len(os.Args) > 1 && os.Args[1] == "--version" {
		_, _ = os.Stdout.WriteString("2.0.0\n")
		os.Exit(0)
	}
	log := os.Getenv("DUOFOLK_CLAUDE_AUTH_LOG")
	previous, _ := os.ReadFile(log)
	_ = os.WriteFile(log, append(previous, 'x'), 0600)
	// The first check waits for the gate file; a later one waits for "<gate>-<n>" only when the
	// test created "<gate>-<n>.hold" before it.
	gate := os.Getenv("DUOFOLK_CLAUDE_AUTH_GATE")
	if n := len(previous) + 1; n > 1 {
		gate = fmt.Sprintf("%s-%d", gate, n)
		if _, err := os.Stat(gate + ".hold"); err != nil {
			gate = ""
		}
	}
	for gate != "" {
		if _, err := os.Stat(gate); err == nil {
			break
		}
		time.Sleep(5 * time.Millisecond)
	}
	_, _ = os.Stdout.WriteString(`{"loggedIn":` + map[string]string{"in": "true", "out": "false"}[os.Getenv("DUOFOLK_CLAUDE_AUTH_FIXTURE")] + "}\n")
	os.Exit(0)
}

// claudeWithFakeCLI is a Claude driver whose CLI is the test binary; the first auth status hangs
// until the returned function opens its gate. checks counts the auth status calls.
func claudeWithFakeCLI(t *testing.T, state string) (c *Claude, open func(), checks func() int) {
	t.Helper()
	exe, err := os.Executable()
	if err != nil {
		t.Fatal(err)
	}
	dir := t.TempDir()
	gate, log := filepath.Join(dir, "gate"), filepath.Join(dir, "calls")
	env := append(os.Environ(), "DUOFOLK_CLAUDE_AUTH_FIXTURE="+state, "DUOFOLK_CLAUDE_AUTH_GATE="+gate, "DUOFOLK_CLAUDE_AUTH_LOG="+log)
	t.Setenv("DUOFOLK_CLAUDE_AUTH_FIXTURE", state) // for the version probe, which uses the test's environment
	c = &Claude{Options: Options{Agent: config.Agent{Executable: exe, Workdir: dir}, Environment: env}}
	t.Cleanup(func() { _ = c.Stop(context.Background()) })
	return c, func() { _ = os.WriteFile(gate, nil, 0600) }, func() int {
		b, _ := os.ReadFile(log)
		return len(b)
	}
}

// The first turn's deadline ends the shared login check, which kills the CLI and would read as
// "not logged in". A turn with time left does not take that as the runtime's state: it checks
// again under its own deadline and succeeds.
func TestSharedCheckThatOutlivesItsTurnIsRetriedByTheOthers(t *testing.T) {
	c, open, checks := claudeWithFakeCLI(t, "in")
	// Long enough for the version probe to start the test binary, even under the race detector.
	short, cancelShort := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancelShort()
	leader := make(chan error, 1)
	go func() { _, err := c.Start(short); leader <- err }()
	waitForCheck(t, checks)
	long, cancelLong := context.WithTimeout(context.Background(), 20*time.Second)
	defer cancelLong()
	waiter := make(chan error, 1)
	go func() { _, err := c.Start(long); waiter <- err }()
	if err := <-leader; !errors.Is(err, context.DeadlineExceeded) {
		t.Fatal("the first turn must end with its own deadline", err)
	}
	open()
	if err := <-waiter; err != nil || long.Err() != nil {
		t.Fatal("the turn with time left failed on the other turn's deadline:", err)
	}
	if n := checks(); n != 2 {
		t.Fatal("the check must run again exactly once", n)
	}
	if _, err := c.Start(context.Background()); err != nil || checks() != 2 {
		t.Fatal("a successful check is cached", err, checks())
	}
}

// When every waiting turn has run out of time, nobody checks again. The turn that starts the
// check has the later deadline and a turn that joins it the earlier one, so when the check ends
// no turn has time left.
func TestSharedCheckIsNotRetriedOnceEveryTurnExpired(t *testing.T) {
	c, open, checks := claudeWithFakeCLI(t, "in")
	defer open()
	last := time.Now().Add(3500 * time.Millisecond)
	leaderCtx, cancelLeader := context.WithDeadline(context.Background(), last)
	defer cancelLeader()
	leader := make(chan error, 1)
	go func() { _, err := c.Start(leaderCtx); leader <- err }()
	waitForCheck(t, checks)
	waiterCtx, cancelWaiter := context.WithDeadline(context.Background(), last.Add(-time.Second))
	defer cancelWaiter()
	if _, err := c.Start(waiterCtx); !errors.Is(err, context.DeadlineExceeded) {
		t.Fatal("the joining turn must end with its own deadline", err)
	}
	if err := <-leader; !errors.Is(err, context.DeadlineExceeded) {
		t.Fatal(err)
	}
	time.Sleep(200 * time.Millisecond)
	if n := checks(); n != 1 {
		t.Fatal("an expired check was retried", n)
	}
}

// A turn that joins the check and runs out of time first leaves the check to the turn that
// started it, which completes it without a second check.
func TestSharedCheckOutlivesAJoinedTurnThatExpires(t *testing.T) {
	c, open, checks := claudeWithFakeCLI(t, "in")
	leaderCtx, cancelLeader := context.WithTimeout(context.Background(), 20*time.Second)
	defer cancelLeader()
	leader := make(chan error, 1)
	go func() { _, err := c.Start(leaderCtx); leader <- err }()
	waitForCheck(t, checks)
	short, cancelShort := context.WithTimeout(context.Background(), 200*time.Millisecond)
	defer cancelShort()
	if _, err := c.Start(short); !errors.Is(err, context.DeadlineExceeded) {
		t.Fatal(err)
	}
	open()
	if err := <-leader; err != nil {
		t.Fatal("the starting turn lost its check", err)
	}
	if n := checks(); n != 1 {
		t.Fatal(n)
	}
}

// Stopping the turn that started the check does not end it for the others.
func TestSharedCheckSurvivesTheStartingTurnsStop(t *testing.T) {
	c, open, checks := claudeWithFakeCLI(t, "in")
	leaderCtx, stop := context.WithCancel(context.Background())
	leader := make(chan error, 1)
	go func() { _, err := c.Start(leaderCtx); leader <- err }()
	waitForCheck(t, checks)
	waiter := make(chan error, 1)
	go func() { _, err := c.Start(context.Background()); waiter <- err }()
	stop()
	if err := <-leader; !errors.Is(err, context.Canceled) {
		t.Fatal(err)
	}
	open()
	if err := <-waiter; err != nil {
		t.Fatal("the other turn lost the check", err)
	}
	if n := checks(); n != 1 {
		t.Fatal("the stopped turn's check ran again", n)
	}
}

// A runtime that really is logged out reports it to every waiting turn, without a retry.
func TestSharedCheckKeepsARealLoginFailure(t *testing.T) {
	c, open, checks := claudeWithFakeCLI(t, "out")
	results := make(chan error, 2)
	for range 2 {
		go func() { _, err := c.Start(context.Background()); results <- err }()
	}
	waitForCheck(t, checks)
	open()
	for range 2 {
		var failure *protocol.Error
		if err := <-results; !errors.As(err, &failure) || failure.Name != "RUNTIME_NOT_LOGGED_IN" {
			t.Fatal(err)
		}
	}
	if n := checks(); n != 1 {
		t.Fatal("a real login failure was checked again", n)
	}
	if !strings.Contains(c.Agent.Executable, string(filepath.Separator)) {
		t.Fatal("the fixture must run the test binary")
	}
}

func waitForCheck(t *testing.T, checks func() int) {
	t.Helper()
	deadline := time.Now().Add(10 * time.Second)
	for checks() == 0 {
		if time.Now().After(deadline) {
			t.Fatal("the login check did not start")
		}
		time.Sleep(time.Millisecond)
	}
}
