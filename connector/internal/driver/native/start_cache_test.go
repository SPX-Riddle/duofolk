package native

import (
	"context"
	"errors"
	"os"
	"path/filepath"
	"sync/atomic"
	"testing"

	"github.com/SPX-Riddle/duofolk/connector/internal/config"
	"github.com/SPX-Riddle/duofolk/connector/internal/driver"
	"github.com/SPX-Riddle/duofolk/connector/internal/store"
)

// probeCounts records how often the runtime checks run; the tests stub the checks themselves.
type probeCounts struct{ version, claude, pi atomic.Int32 }

func stubProbes(t *testing.T) *probeCounts {
	t.Helper()
	counts := &probeCounts{}
	originalVersion, originalClaude, originalPi := probeVersion, claudeLoginCheck, piLoginCheck
	probeVersion = func(context.Context, string, string) (string, error) {
		counts.version.Add(1)
		return "1.0.0", nil
	}
	claudeLoginCheck = func(context.Context, Options) error {
		counts.claude.Add(1)
		return nil
	}
	piLoginCheck = func(context.Context, Options) (string, error) {
		counts.pi.Add(1)
		return "model", nil
	}
	t.Cleanup(func() {
		probeVersion, claudeLoginCheck, piLoginCheck = originalVersion, originalClaude, originalPi
	})
	return counts
}

func TestClaudeChecksRuntimeOncePerTurnPairAndRechecksAfterConfigChangeOrFailure(t *testing.T) {
	counts := stubProbes(t)
	path := filepath.Join(t.TempDir(), "sessions.json")
	sessions, err := store.OpenSessions(path)
	if err != nil {
		t.Fatal(err)
	}
	exe, err := os.Executable()
	if err != nil {
		t.Fatal(err)
	}
	c := &Claude{Options: Options{Agent: config.Agent{Executable: exe, Workdir: t.TempDir()},
		Environment: append(os.Environ(), "DUOFOLK_RUNTIME_FIXTURE=1"), Sessions: sessions}}
	t.Cleanup(func() { _ = c.Stop(context.Background()) })
	// Two turns of one context: the engine calls Start before each one.
	for i := 0; i < 2; i++ {
		if _, err = c.Start(context.Background()); err != nil {
			t.Fatal(err)
		}
	}
	if counts.version.Load() != 1 || counts.claude.Load() != 1 {
		t.Fatal("two turns must share one version and login check", counts.version.Load(), counts.claude.Load())
	}
	// The second turn of the same context reuses the live session process.
	first, err := c.OpenSession(context.Background(), "context", "full")
	if err != nil {
		t.Fatal(err)
	}
	second, err := c.OpenSession(context.Background(), "context", "full")
	if err != nil || second != first {
		t.Fatal("second turn reopened the session", err)
	}
	// A configuration change invalidates the cached check.
	c.Configure(config.Agent{Executable: exe, Workdir: t.TempDir()})
	if _, err = c.Start(context.Background()); err != nil {
		t.Fatal(err)
	}
	if counts.version.Load() != 2 || counts.claude.Load() != 2 {
		t.Fatal("config change must recheck the runtime", counts.version.Load(), counts.claude.Load())
	}
	// A failed check must not be served from the cache on the next turn. The stub is installed
	// for a configuration the cache has not seen, so Start reaches the probe.
	c.Configure(config.Agent{Executable: exe, Workdir: t.TempDir()})
	probeVersion = func(context.Context, string, string) (string, error) {
		counts.version.Add(1)
		return "", errors.New("probe failed")
	}
	if _, err = c.Start(context.Background()); err == nil {
		t.Fatal("failed probe accepted")
	}
	probeVersion = func(context.Context, string, string) (string, error) {
		counts.version.Add(1)
		return "1.0.0", nil
	}
	if _, err = c.Start(context.Background()); err != nil {
		t.Fatal(err)
	}
	if counts.version.Load() != 4 {
		t.Fatal("a failed start must be retried on the next turn", counts.version.Load())
	}
}

func TestPiChecksRuntimeOnceAndRechecksAfterConfigChange(t *testing.T) {
	counts := stubProbes(t)
	p, _ := piTestDriver(t)
	for i := 0; i < 2; i++ {
		if _, err := p.Start(context.Background()); err != nil {
			t.Fatal(err)
		}
	}
	if counts.version.Load() != 1 || counts.pi.Load() != 1 {
		t.Fatal("two turns must share one version and login check", counts.version.Load(), counts.pi.Load())
	}
	first := openPiTestSession(t, p, "context", "full")
	if openPiTestSession(t, p, "context", "full") != first {
		t.Fatal("second turn reopened the session")
	}
	p.Configure(config.Agent{Executable: p.Agent.Executable, Workdir: t.TempDir()})
	if _, err := p.Start(context.Background()); err != nil {
		t.Fatal(err)
	}
	if counts.version.Load() != 2 || counts.pi.Load() != 2 {
		t.Fatal("config change must recheck the runtime", counts.version.Load(), counts.pi.Load())
	}
}

func TestACPReusesLiveSessionAcrossTurns(t *testing.T) {
	sessions, _ := savedSessions(t)
	r := &acpReplay{done: make(chan struct{})}
	a := &ACP{Options: Options{Agent: config.Agent{Runtime: "dsh"}, Sessions: sessions}, client: r}
	first, err := a.OpenSession(context.Background(), "context", "full")
	if err != nil {
		t.Fatal(err)
	}
	if _, err = first.Run(context.Background(), driver.Input{Message: "one"}, make(chan driver.Event, 8)); err != nil {
		t.Fatal(err)
	}
	// A second turn of the same context must not resume or load the session again.
	second, err := a.OpenSession(context.Background(), "context", "full")
	if err != nil || second != first {
		t.Fatal("second turn reopened the session", err)
	}
	if _, err = second.Run(context.Background(), driver.Input{Message: "two"}, make(chan driver.Event, 8)); err != nil {
		t.Fatal(err)
	}
	methods := r.methods
	if len(methods) != 3 || methods[0] != "session/new" || methods[1] != "session/prompt" || methods[2] != "session/prompt" {
		t.Fatal("the second turn must reuse the live session", methods)
	}
	// A different mode rebuilds it.
	if _, err = a.OpenSession(context.Background(), "context", "restricted"); err != nil {
		t.Fatal(err)
	}
	// This replay advertises no resume, so a rebuild creates a new native session.
	if len(r.methods) != 4 || r.methods[3] != "session/new" {
		t.Fatal("a changed mode must rebuild", r.methods)
	}
}

func TestCodexReusesLiveThreadAcrossTurns(t *testing.T) {
	sessions, _ := savedSessions(t)
	r := &codexReplay{done: make(chan struct{})}
	c := &Codex{Options: Options{Sessions: sessions}, client: r}
	first, err := c.OpenSession(context.Background(), "context", "full")
	if err != nil {
		t.Fatal(err)
	}
	if _, err = first.Run(context.Background(), driver.Input{Message: "one"}, make(chan driver.Event, 8)); err != nil {
		t.Fatal(err)
	}
	second, err := c.OpenSession(context.Background(), "context", "full")
	if err != nil || second != first {
		t.Fatal("second turn reopened the thread", err)
	}
	if _, err = second.Run(context.Background(), driver.Input{Message: "two"}, make(chan driver.Event, 8)); err != nil {
		t.Fatal(err)
	}
	methods := r.methods
	if len(methods) != 3 || methods[0] != "thread/resume" || methods[1] != "turn/start" || methods[2] != "turn/start" {
		t.Fatal("the second turn must reuse the live thread", methods)
	}
}

// errRelaunch stops a restarted Start at the version probe, so no real runtime is launched.
var errRelaunch = errors.New("relaunch reached the version probe")

func stubFailingProbe(t *testing.T) *atomic.Int32 {
	t.Helper()
	counts := stubProbes(t)
	probeVersion = func(context.Context, string, string) (string, error) {
		counts.version.Add(1)
		return "", errRelaunch
	}
	return &counts.version
}

func TestDSHConfigureLetsTheRunningTurnFinishAndTheNextStartRelaunches(t *testing.T) {
	probes := stubFailingProbe(t)
	sessions, _ := savedSessions(t)
	r := &acpReplay{done: make(chan struct{}), promptStarted: make(chan struct{}), promptGate: make(chan struct{})}
	d := &acpByMode{Options: Options{Agent: config.Agent{Runtime: "dsh"}, Sessions: sessions}}
	worker := &ACP{Options: d.Options, processMode: "full", client: r}
	d.workers = map[string]*ACP{"full": worker}
	session, err := d.OpenSession(context.Background(), "context", "full")
	if err != nil {
		t.Fatal(err)
	}
	result := make(chan error, 1)
	go func() {
		_, err := session.Run(context.Background(), driver.Input{Message: "long"}, make(chan driver.Event, 8))
		result <- err
	}()
	<-r.promptStarted
	d.Configure(config.Agent{Runtime: "dsh", Workdir: t.TempDir()})
	// A turn that starts meanwhile joins the old process instead of killing the running one.
	if _, err = d.Start(context.Background()); err != nil || r.closed || probes.Load() != 0 {
		t.Fatal("the process was replaced under a running turn", err, r.closed, probes.Load())
	}
	close(r.promptGate)
	if err = <-result; err != nil {
		t.Fatal("the running turn must finish normally", err)
	}
	if _, err = d.Start(context.Background()); !errors.Is(err, errRelaunch) || !r.closed || probes.Load() != 1 {
		t.Fatal("the next Start must close the old process and start again", err, r.closed, probes.Load())
	}
	if worker.live != nil {
		t.Fatal("sessions of the old process survived the relaunch")
	}
}

func TestCodexConfigureLetsTheRunningTurnFinishAndTheNextStartRelaunches(t *testing.T) {
	probes := stubFailingProbe(t)
	sessions, _ := savedSessions(t)
	r := &codexReplay{done: make(chan struct{}), started: make(chan struct{}), gate: make(chan struct{})}
	c := &Codex{Options: Options{Sessions: sessions}, client: r}
	session, err := c.OpenSession(context.Background(), "context", "full")
	if err != nil {
		t.Fatal(err)
	}
	result := make(chan error, 1)
	go func() {
		_, err := session.Run(context.Background(), driver.Input{Message: "long"}, make(chan driver.Event, 8))
		result <- err
	}()
	<-r.started
	c.Configure(config.Agent{Workdir: t.TempDir()})
	if _, err = c.Start(context.Background()); err != nil || r.closed || probes.Load() != 0 {
		t.Fatal("the app server was replaced under a running turn", err, r.closed, probes.Load())
	}
	close(r.gate)
	if err = <-result; err != nil {
		t.Fatal("the running turn must finish normally", err)
	}
	if _, err = c.Start(context.Background()); !errors.Is(err, errRelaunch) || !r.closed || probes.Load() != 1 {
		t.Fatal("the next Start must close the old app server and start again", err, r.closed, probes.Load())
	}
}

func TestACPFailedTurnDropsTheLiveSessionAndCancelledTurnKeepsIt(t *testing.T) {
	sessions, _ := savedSessions(t)
	r := &acpReplay{done: make(chan struct{}), promptErr: errors.New("prompt failed")}
	a := &ACP{Options: Options{Agent: config.Agent{Runtime: "dsh"}, Sessions: sessions}, client: r, resume: true}
	first, err := a.OpenSession(context.Background(), "context", "full")
	if err != nil {
		t.Fatal(err)
	}
	if _, err = first.Run(context.Background(), driver.Input{Message: "one"}, make(chan driver.Event, 8)); err == nil {
		t.Fatal("failed prompt accepted")
	}
	// The next turn restores the session the usual way instead of reusing the failed one.
	r.promptErr = nil
	second, err := a.OpenSession(context.Background(), "context", "full")
	if err != nil || second == first || r.methods[len(r.methods)-1] != "session/resume" {
		t.Fatal("a failed session was reused", err, r.methods)
	}
	// A cancelled turn is not a broken session.
	r.promptStarted, r.promptGate = make(chan struct{}), make(chan struct{})
	cancelled, cancel := context.WithCancel(context.Background())
	cancel()
	if _, err = second.Run(cancelled, driver.Input{Message: "two"}, make(chan driver.Event, 8)); !errors.Is(err, context.Canceled) {
		t.Fatal("the turn was not cancelled", err)
	}
	if third, err := a.OpenSession(context.Background(), "context", "full"); err != nil || third != second {
		t.Fatal("a cancelled turn dropped the live session", err)
	}
}

func TestCodexFailedTurnDropsTheLiveThread(t *testing.T) {
	sessions, _ := savedSessions(t)
	r := &codexReplay{done: make(chan struct{}), startError: errors.New("turn failed")}
	c := &Codex{Options: Options{Sessions: sessions}, client: r}
	first, err := c.OpenSession(context.Background(), "context", "full")
	if err != nil {
		t.Fatal(err)
	}
	if _, err = first.Run(context.Background(), driver.Input{Message: "one"}, make(chan driver.Event, 8)); err == nil {
		t.Fatal("failed turn accepted")
	}
	r.startError = nil
	second, err := c.OpenSession(context.Background(), "context", "full")
	if err != nil || second == first || r.methods[len(r.methods)-1] != "thread/resume" {
		t.Fatal("a failed thread was reused", err, r.methods)
	}
	// A turn that succeeds keeps the thread for the next one.
	if _, err = second.Run(context.Background(), driver.Input{Message: "two"}, make(chan driver.Event, 8)); err != nil {
		t.Fatal(err)
	}
	if third, err := c.OpenSession(context.Background(), "context", "full"); err != nil || third != second {
		t.Fatal("a successful turn dropped the live thread", err)
	}
}
