package native

import (
	"context"
	"encoding/json"
	"errors"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/SPX-Riddle/duofolk/connector/internal/config"
	"github.com/SPX-Riddle/duofolk/connector/internal/driver"
	"github.com/SPX-Riddle/duofolk/connector/internal/rpc"
)

// stuckRPC is an ACP and Codex runtime whose session open hangs for the context key "stuck"
// until the caller gives up. Opens of other keys answer at once.
type stuckRPC struct {
	mu      sync.Mutex
	opens   map[string]int
	entered chan string
	handler func(rpc.Message)
}

func newStuckRPC() *stuckRPC {
	return &stuckRPC{opens: map[string]int{}, entered: make(chan string, 16)}
}

func (r *stuckRPC) Call(ctx context.Context, method string, params, response any) error {
	id := ""
	switch method {
	case "session/new", "thread/start":
		cwd, _ := params.(map[string]any)["cwd"].(string)
		r.mu.Lock()
		r.opens[cwd]++
		r.mu.Unlock()
		r.entered <- cwd
		if cwd == "stuck" {
			<-ctx.Done()
			return ctx.Err()
		}
		id = cwd + "-session"
	case "session/prompt":
	case "turn/start":
		thread := params.(map[string]any)["threadId"]
		data, _ := json.Marshal(map[string]any{"threadId": thread, "turn": map[string]string{"id": "turn-1", "status": "completed"}})
		r.mu.Lock()
		handler := r.handler
		r.mu.Unlock()
		handler(rpc.Message{Method: "turn/completed", Params: data})
		return json.Unmarshal([]byte(`{"turn":{"id":"turn-1"}}`), response)
	default:
		return errors.New("unexpected method " + method)
	}
	result := map[string]any{"sessionId": id, "thread": map[string]any{"id": id, "turns": []any{}}, "stopReason": "end_turn"}
	data, _ := json.Marshal(result)
	if response == nil {
		return nil
	}
	return json.Unmarshal(data, response)
}
func (r *stuckRPC) Notify(string, any) error { return nil }
func (r *stuckRPC) Handle(_ string, h func(rpc.Message)) {
	r.mu.Lock()
	r.handler = h
	r.mu.Unlock()
}
func (r *stuckRPC) Done() <-chan struct{} { return nil }
func (r *stuckRPC) Close() error          { return nil }
func (r *stuckRPC) count(key string) int {
	r.mu.Lock()
	defer r.mu.Unlock()
	return r.opens[key]
}

// lockDriver opens the session of a context key in a workdir named after it, so stuckRPC can
// tell the keys apart.
type lockDriver interface {
	OpenSession(ctx context.Context, key, mode string) (driver.Session, error)
	Discard(string) error
	setWorkdir(string)
}

func (a *ACP) setWorkdir(dir string)   { a.mu.Lock(); a.Agent.Workdir = dir; a.mu.Unlock() }
func (c *Codex) setWorkdir(dir string) { c.mu.Lock(); c.Agent.Workdir = dir; c.mu.Unlock() }

// A session that hangs while it opens must not hold up the Agent's other conversations, its own
// Discard, or turns waiting for it beyond their own deadline.
func TestStuckSessionOpenDoesNotBlockOtherSessions(t *testing.T) {
	for name, build := range map[string]func(*stuckRPC) lockDriver{
		"acp": func(r *stuckRPC) lockDriver {
			sessions, _ := savedSessions(t)
			return &ACP{Options: Options{Agent: config.Agent{Runtime: "dsh"}, Sessions: sessions}, client: r}
		},
		"codex": func(r *stuckRPC) lockDriver {
			sessions, _ := savedSessions(t)
			return &Codex{Options: Options{Sessions: sessions}, client: r}
		},
	} {
		t.Run(name, func(t *testing.T) {
			r := newStuckRPC()
			d := build(r)
			d.setWorkdir("stuck")
			stuckCtx, cancelStuck := context.WithTimeout(context.Background(), 400*time.Millisecond)
			defer cancelStuck()
			stuckDone := make(chan error, 1)
			began := time.Now()
			go func() {
				_, err := d.OpenSession(stuckCtx, "stuck", "full")
				stuckDone <- err
			}()
			<-r.entered
			// The clock starts before setWorkdir, which takes the driver lock too: a lock held by
			// the stuck open must show up as waiting.
			start := time.Now()
			// The workdir is read when an open starts, so the next keys open in their own directory.
			d.setWorkdir("other")
			ctx, cancel := context.WithTimeout(context.Background(), time.Second)
			defer cancel()
			session, err := d.OpenSession(ctx, "other", "full")
			if err != nil {
				t.Fatal(err)
			}
			if _, err = session.Run(ctx, driver.Input{Message: "hello"}, make(chan driver.Event, 8)); err != nil {
				t.Fatal("the other conversation could not finish a turn", err)
			}
			if elapsed := time.Since(start); elapsed > 200*time.Millisecond {
				t.Fatal("another conversation waited for the stuck open", elapsed)
			}
			discarded := make(chan error, 1)
			go func() { discarded <- d.Discard("stuck") }()
			select {
			case err := <-discarded:
				if err != nil {
					t.Fatal(err)
				}
			case <-time.After(200 * time.Millisecond):
				t.Fatal("Discard waited for the stuck open")
			}
			select {
			case err := <-stuckDone:
				if !errors.Is(err, context.DeadlineExceeded) {
					t.Fatal("the stuck open must fail with its own deadline", err)
				}
				if elapsed := time.Since(began); elapsed < 350*time.Millisecond {
					t.Fatal("the stuck open failed before its deadline", elapsed)
				}
			case <-time.After(2 * time.Second):
				t.Fatal("the stuck open never returned")
			}
		})
	}
}

// Two turns of one context share one open; a turn that joins the open keeps its own deadline.
func TestConcurrentOpensOfOneKeyShareOneRuntimeCall(t *testing.T) {
	r := newStuckRPC()
	sessions, _ := savedSessions(t)
	a := &ACP{Options: Options{Agent: config.Agent{Runtime: "dsh", Workdir: "stuck"}, Sessions: sessions}, client: r}
	leader, cancelLeader := context.WithTimeout(context.Background(), 2*time.Second)
	defer cancelLeader()
	leaderDone := make(chan error, 1)
	go func() {
		_, err := a.OpenSession(leader, "same", "full")
		leaderDone <- err
	}()
	<-r.entered
	short, cancelShort := context.WithTimeout(context.Background(), 50*time.Millisecond)
	defer cancelShort()
	start := time.Now()
	if _, err := a.OpenSession(short, "same", "full"); !errors.Is(err, context.DeadlineExceeded) {
		t.Fatal("the joining turn must stop at its own deadline", err)
	}
	if elapsed := time.Since(start); elapsed > 500*time.Millisecond {
		t.Fatal("the joining turn waited for the leader's deadline", elapsed)
	}
	if n := r.count("stuck"); n != 1 {
		t.Fatal("a second open of the same key reached the runtime", n)
	}
	select {
	case err := <-leaderDone:
		t.Fatal("the joining turn's deadline ended the shared open", err)
	default:
	}
	cancelLeader()
	if err := <-leaderDone; !errors.Is(err, context.Canceled) {
		t.Fatal(err)
	}
}

// A stopped turn does not end the open that another turn of the same context still waits for.
func TestStoppedTurnLeavesTheSharedOpenToTheOthers(t *testing.T) {
	sessions, _ := savedSessions(t)
	gate := make(chan struct{})
	var calls atomic.Int32
	r := &acpReplay{}
	a := &ACP{Options: Options{Agent: config.Agent{Runtime: "dsh"}, Sessions: sessions}, client: &gatedRPC{acpRPC: r, gate: gate, calls: &calls}}
	first, stop := context.WithCancel(context.Background())
	firstDone := make(chan error, 1)
	go func() { _, err := a.OpenSession(first, "same", "full"); firstDone <- err }()
	waitCalls(t, &calls, 1)
	secondDone := make(chan error, 1)
	go func() { _, err := a.OpenSession(context.Background(), "same", "full"); secondDone <- err }()
	stop()
	if err := <-firstDone; !errors.Is(err, context.Canceled) {
		t.Fatal(err)
	}
	close(gate)
	if err := <-secondDone; err != nil {
		t.Fatal("the other turn lost the open the stopped turn started", err)
	}
	if calls.Load() != 1 {
		t.Fatal("the open ran again", calls.Load())
	}
}

// gatedRPC holds session/new until gate closes and ignores the caller's cancellation, like a
// runtime that is slow to answer.
type gatedRPC struct {
	acpRPC
	gate  chan struct{}
	calls *atomic.Int32
}

func (g *gatedRPC) Call(ctx context.Context, method string, params, response any) error {
	if method == "session/new" {
		g.calls.Add(1)
		select {
		case <-g.gate:
		case <-time.After(5 * time.Second):
		}
		return g.acpRPC.Call(context.Background(), method, params, response)
	}
	return g.acpRPC.Call(ctx, method, params, response)
}

func waitCalls(t *testing.T, calls *atomic.Int32, n int32) {
	t.Helper()
	deadline := time.Now().Add(2 * time.Second)
	for calls.Load() < n {
		if time.Now().After(deadline) {
			t.Fatal("the runtime was not called")
		}
		time.Sleep(time.Millisecond)
	}
}

// DSH, Copilot and Vibe run one process per run mode; a hanging worker blocks neither the other
// mode nor Discard.
func TestStuckModeWorkerDoesNotBlockTheOtherMode(t *testing.T) {
	sessions, _ := savedSessions(t)
	stuck, other := newStuckRPC(), newStuckRPC()
	d := &acpByMode{Options: Options{Agent: config.Agent{Runtime: "dsh"}, Sessions: sessions}}
	d.workers = map[string]*ACP{
		"full":       {Options: Options{Agent: config.Agent{Runtime: "dsh", Workdir: "stuck"}, Sessions: sessions}, client: stuck},
		"restricted": {Options: Options{Agent: config.Agent{Runtime: "dsh", Workdir: "other"}, Sessions: sessions}, client: other},
	}
	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
	defer cancel()
	go func() { _, _ = d.OpenSession(ctx, "a", "full") }()
	<-stuck.entered
	start := time.Now()
	if _, err := d.OpenSession(context.Background(), "b", "restricted"); err != nil {
		t.Fatal(err)
	}
	if err := d.Discard("a"); err != nil {
		t.Fatal(err)
	}
	if elapsed := time.Since(start); elapsed > 200*time.Millisecond {
		t.Fatal("the other mode waited for the stuck worker", elapsed)
	}
}

// Start runs its check once for concurrent turns; a turn that gives up does not end it.
func TestConcurrentStartsShareOneCheck(t *testing.T) {
	counts := stubProbes(t)
	release := make(chan struct{})
	claudeLoginCheck = func(context.Context, Options) error {
		counts.claude.Add(1)
		<-release
		return nil
	}
	c := &Claude{Options: Options{Agent: config.Agent{Executable: "claude"}}}
	t.Cleanup(func() { _ = c.Stop(context.Background()) })
	done := make(chan error, 1)
	go func() { _, err := c.Start(context.Background()); done <- err }()
	waitCalls(t, &counts.claude, 1)
	short, cancel := context.WithTimeout(context.Background(), 30*time.Millisecond)
	defer cancel()
	if _, err := c.Start(short); !errors.Is(err, context.DeadlineExceeded) {
		t.Fatal("a waiting turn must stop at its own deadline", err)
	}
	close(release)
	if err := <-done; err != nil {
		t.Fatal(err)
	}
	if _, err := c.Start(context.Background()); err != nil || counts.claude.Load() != 1 {
		t.Fatal("the check must run once", err, counts.claude.Load())
	}
}

// Pi confirms each session in its own process; a process that never confirms holds up no other key.
func TestPiStuckSessionOpenDoesNotBlockOtherSessions(t *testing.T) {
	p, _ := piTestDriver(t)
	normal := p.Environment
	p.mu.Lock()
	p.Environment = append(append([]string{}, normal...), "DUOFOLK_PI_FIXTURE_BEHAVIOR=wait-until-cancelled")
	p.mu.Unlock()
	stuck, cancel := context.WithTimeout(context.Background(), 600*time.Millisecond)
	defer cancel()
	stuckDone := make(chan error, 1)
	go func() { _, err := p.OpenSession(stuck, "stuck", "full"); stuckDone <- err }()
	deadline := time.Now().Add(2 * time.Second)
	for {
		p.mu.Lock()
		opening := p.opening["stuck"] != nil
		p.mu.Unlock()
		if opening {
			break
		}
		if time.Now().After(deadline) {
			t.Fatal("the stuck open did not start")
		}
		time.Sleep(time.Millisecond)
	}
	p.mu.Lock()
	p.Environment = normal
	p.mu.Unlock()
	start := time.Now()
	s := openPiTestSession(t, p, "other", "full")
	out, err := s.Run(context.Background(), driver.Input{Message: "done"}, make(chan driver.Event, 8))
	if err != nil || out.Text != "done" {
		t.Fatal(out, err)
	}
	if err = p.Discard("stuck"); err != nil {
		t.Fatal(err)
	}
	if elapsed := time.Since(start); elapsed > 500*time.Millisecond {
		t.Fatal("another conversation waited for the stuck open", elapsed)
	}
	if err = <-stuckDone; !errors.Is(err, context.DeadlineExceeded) {
		t.Fatal("the stuck open must fail with its own deadline", err)
	}
}
