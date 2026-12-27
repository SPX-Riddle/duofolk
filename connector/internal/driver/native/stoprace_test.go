package native

import (
	"context"
	"errors"
	"os"
	"path/filepath"
	"strconv"
	"testing"
	"time"

	"github.com/SPX-Riddle/duofolk/connector/internal/config"
	"github.com/SPX-Riddle/duofolk/connector/internal/driver"
	"github.com/SPX-Riddle/duofolk/connector/internal/process"
)

// holdCheck makes the n-th login check of a Claude driver from claudeWithFakeCLI wait for the
// returned function.
func holdCheck(t *testing.T, c *Claude, n int) func() {
	t.Helper()
	gate := ""
	for _, entry := range c.Environment {
		if v, ok := cutPrefix(entry, "DUOFOLK_CLAUDE_AUTH_GATE="); ok {
			gate = v + "-" + strconv.Itoa(n)
		}
	}
	if err := os.WriteFile(gate+".hold", nil, 0600); err != nil {
		t.Fatal(err)
	}
	return func() { _ = os.WriteFile(gate, nil, 0600) }
}

func cutPrefix(s, prefix string) (string, bool) {
	if len(s) >= len(prefix) && s[:len(prefix)] == prefix {
		return s[len(prefix):], true
	}
	return "", false
}

func waitChecks(t *testing.T, checks func() int, n int) {
	t.Helper()
	deadline := time.Now().Add(10 * time.Second)
	for checks() < n {
		if time.Now().After(deadline) {
			t.Fatal("the login check did not start", checks())
		}
		time.Sleep(time.Millisecond)
	}
}

func claudeCached(c *Claude) bool {
	c.mu.Lock()
	defer c.mu.Unlock()
	_, ok := c.checked.get(c.Agent)
	return ok
}

// A login check that a Stop overtook does not report success and leaves no cached check.
func TestClaudeCheckOvertakenByStopDoesNotSucceed(t *testing.T) {
	c, open, checks := claudeWithFakeCLI(t, "in")
	old := make(chan error, 1)
	go func() { _, err := c.Start(context.Background()); old <- err }()
	waitChecks(t, checks, 1)
	if err := c.Stop(context.Background()); err != nil {
		t.Fatal(err)
	}
	open()
	if err := <-old; !errors.Is(err, errStopped) {
		t.Fatal("the overtaken check reported", err)
	}
	if claudeCached(c) {
		t.Fatal("the overtaken check filled the cache")
	}
	// The next lifecycle checks again, and a successful check is then reused within it.
	if _, err := c.Start(context.Background()); err != nil || checks() != 2 {
		t.Fatal(err, checks())
	}
	if _, err := c.Start(context.Background()); err != nil || checks() != 2 {
		t.Fatal("a check of the same lifecycle must be reused", err, checks())
	}
}

// After a Stop the new lifecycle's check runs while the old one is still out. The old one ends
// first and must leave the new one's record, then the new one ends and is cached.
func TestClaudeOldCheckLeavesTheNewLifecyclesCheck(t *testing.T) {
	c, openFirst, checks := claudeWithFakeCLI(t, "in")
	old := make(chan error, 1)
	go func() { _, err := c.Start(context.Background()); old <- err }()
	waitChecks(t, checks, 1)
	if err := c.Stop(context.Background()); err != nil {
		t.Fatal(err)
	}
	openSecond := holdCheck(t, c, 2)
	fresh := make(chan error, 1)
	go func() { _, err := c.Start(context.Background()); fresh <- err }()
	waitChecks(t, checks, 2)
	openFirst()
	if err := <-old; !errors.Is(err, errStopped) {
		t.Fatal(err)
	}
	c.mu.Lock()
	pending := c.starting != nil
	c.mu.Unlock()
	if !pending || claudeCached(c) {
		t.Fatal("the old check removed or replaced the new lifecycle's check", pending)
	}
	openSecond()
	if err := <-fresh; err != nil || !claudeCached(c) {
		t.Fatal(err)
	}
}

// When the new lifecycle's check finished first, the old one ending later changes nothing.
func TestClaudeOldCheckDoesNotReplaceANewerResult(t *testing.T) {
	c, openFirst, checks := claudeWithFakeCLI(t, "in")
	old := make(chan error, 1)
	go func() { _, err := c.Start(context.Background()); old <- err }()
	waitChecks(t, checks, 1)
	if err := c.Stop(context.Background()); err != nil {
		t.Fatal(err)
	}
	if _, err := c.Start(context.Background()); err != nil {
		t.Fatal(err)
	}
	openFirst()
	if err := <-old; !errors.Is(err, errStopped) {
		t.Fatal(err)
	}
	if _, err := c.Start(context.Background()); err != nil || checks() != 2 {
		t.Fatal("the new lifecycle's check was lost", err, checks())
	}
}

// Pi's check, overtaken by a Stop, neither succeeds nor caches; the next lifecycle checks again.
func TestPiCheckOvertakenByStopDoesNotSucceed(t *testing.T) {
	counts := stubProbes(t)
	gates := []chan struct{}{make(chan struct{}), make(chan struct{})}
	piLoginCheck = func(context.Context, Options) (string, error) {
		n := counts.pi.Add(1)
		<-gates[min(int(n), 2)-1]
		return "model", nil
	}
	p := &Pi{Options: Options{Agent: config.Agent{Executable: "pi"}}}
	t.Cleanup(func() { _ = p.Stop(context.Background()) })
	old := make(chan error, 1)
	go func() { _, err := p.Start(context.Background()); old <- err }()
	waitCalls(t, &counts.pi, 1)
	if err := p.Stop(context.Background()); err != nil {
		t.Fatal(err)
	}
	fresh := make(chan error, 1)
	go func() { _, err := p.Start(context.Background()); fresh <- err }()
	waitCalls(t, &counts.pi, 2)
	close(gates[0])
	if err := <-old; !errors.Is(err, errStopped) {
		t.Fatal("the overtaken check reported", err)
	}
	p.mu.Lock()
	pending, cached := p.starting != nil, false
	_, cached = p.checked.get(p.Agent)
	p.mu.Unlock()
	if !pending || cached {
		t.Fatal("the old check touched the new lifecycle", pending, cached)
	}
	close(gates[1])
	if err := <-fresh; err != nil {
		t.Fatal(err)
	}
	if _, err := p.Start(context.Background()); err != nil || counts.pi.Load() != 2 {
		t.Fatal("a check of the same lifecycle must be reused", err, counts.pi.Load())
	}
}

// A Pi open that a Stop overtook before the runtime confirmed it gives no session, closes its
// process and leaves the session the next lifecycle opened for the key.
func TestPiOpenOvertakenByStopClosesItsProcess(t *testing.T) {
	p, path := piTestDriver(t)
	gate := filepath.Join(t.TempDir(), "ready")
	normal := p.Environment
	p.mu.Lock()
	p.Environment = append(append([]string{}, normal...), "DUOFOLK_PI_READY_GATE="+gate)
	p.mu.Unlock()
	old := make(chan error, 1)
	go func() { _, err := p.OpenSession(context.Background(), "key", "full"); old <- err }()
	waitPiOpening(t, p, "key")
	if err := p.Stop(context.Background()); err != nil {
		t.Fatal(err)
	}
	p.mu.Lock()
	p.Environment = normal
	p.mu.Unlock()
	fresh := openPiTestSession(t, p, "key", "full")
	if err := os.WriteFile(gate, nil, 0600); err != nil {
		t.Fatal(err)
	}
	if err := <-old; !errors.Is(err, errStopped) {
		t.Fatal(err)
	}
	p.mu.Lock()
	current := p.sessions["key"]
	p.mu.Unlock()
	if current != fresh || onDisk(t, path, "key") != fresh.id {
		t.Fatal("the overtaken open replaced the new lifecycle's session")
	}
	if exited(fresh.process) {
		t.Fatal("the new session's process was closed")
	}
}

func waitPiOpening(t *testing.T, p *Pi, key string) {
	t.Helper()
	deadline := time.Now().Add(5 * time.Second)
	for {
		p.mu.Lock()
		opening := p.opening[key] != nil
		p.mu.Unlock()
		if opening {
			return
		}
		if time.Now().After(deadline) {
			t.Fatal("the open did not start")
		}
		time.Sleep(time.Millisecond)
	}
}

// openStopRace opens key and stops the driver, either once the open published its session or
// while it is still pending, as soon as its open is registered. Run with -race: the open's
// completion and Stop must agree through the driver lock. Either way the driver ends with no
// session and no open, and a session handed out before the Stop has its process closed.
func openStopRace(t *testing.T, pending bool, open func() (driver.Session, error), ready func() bool,
	stop func(), process func(driver.Session) *process.Process, empty func() bool) {
	t.Helper()
	result := make(chan driver.Session, 1)
	go func() {
		s, _ := open()
		result <- s
	}()
	deadline := time.Now().Add(5 * time.Second)
	for !ready() && time.Now().Before(deadline) {
		time.Sleep(50 * time.Microsecond)
	}
	stop()
	if s := <-result; s != nil {
		select {
		case <-process(s).Done:
		case <-time.After(5 * time.Second):
			t.Fatal("the stopped session's process still runs")
		}
	} else if !pending {
		t.Fatal("the open published no session before the Stop")
	}
	if !empty() {
		t.Fatal("a session or an open outlived the Stop")
	}
}

func TestClaudeOpenAndStopAgreeOnTheSession(t *testing.T) {
	exe, err := os.Executable()
	if err != nil {
		t.Fatal(err)
	}
	for i := range 20 {
		sessions, _ := savedSessions(t)
		c := &Claude{Options: Options{Agent: config.Agent{Executable: exe, Workdir: t.TempDir()},
			Environment: append(os.Environ(), "DUOFOLK_RUNTIME_FIXTURE=1"), Sessions: sessions}}
		pending := i%2 == 1
		openStopRace(t, pending,
			func() (driver.Session, error) { return c.OpenSession(context.Background(), "key", "full") },
			func() bool {
				c.mu.Lock()
				defer c.mu.Unlock()
				return c.sessions["key"] != nil || pending && c.opening["key"] != nil
			},
			func() { _ = c.Stop(context.Background()) },
			func(s driver.Session) *process.Process { return s.(*claudeSession).process },
			func() bool { c.mu.Lock(); defer c.mu.Unlock(); return len(c.sessions) == 0 && len(c.opening) == 0 },
		)
	}
}

func TestPiOpenAndStopAgreeOnTheSession(t *testing.T) {
	for i := range 20 {
		p, _ := piTestDriver(t)
		pending := i%2 == 1
		openStopRace(t, pending,
			func() (driver.Session, error) { return p.OpenSession(context.Background(), "key", "full") },
			func() bool {
				p.mu.Lock()
				defer p.mu.Unlock()
				return p.sessions["key"] != nil || pending && p.opening["key"] != nil
			},
			func() { _ = p.Stop(context.Background()) },
			func(s driver.Session) *process.Process { return s.(*piSession).process },
			func() bool { p.mu.Lock(); defer p.mu.Unlock(); return len(p.sessions) == 0 && len(p.opening) == 0 },
		)
	}
}
