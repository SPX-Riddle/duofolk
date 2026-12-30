package native

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"sync"
	"testing"
	"time"

	"github.com/SPX-Riddle/duofolk/connector/internal/config"
	"github.com/SPX-Riddle/duofolk/connector/internal/driver"
	"github.com/SPX-Riddle/duofolk/connector/internal/rpc"
	"github.com/SPX-Riddle/duofolk/connector/internal/store"
)

// orderedRPC answers the n-th session/new or thread/start with session "s<n>" once gate n is
// released; calls without a gate answer at once. entered reports each call as it arrives.
type orderedRPC struct {
	mu      sync.Mutex
	calls   int
	gates   map[int]chan struct{}
	entered chan int
	// prefix names the sessions, "s" by default; methods records every call.
	prefix  string
	methods []string
	// honor makes the gate of a call also end with the caller's context; fail makes a call fail
	// once it is let through.
	honor map[int]bool
	fail  map[int]error
}

func newOrderedRPC(gated ...int) *orderedRPC {
	r := &orderedRPC{gates: map[int]chan struct{}{}, entered: make(chan int, 16)}
	for _, n := range gated {
		r.gates[n] = make(chan struct{})
	}
	return r
}

func (r *orderedRPC) release(n int) { close(r.gates[n]) }

func (r *orderedRPC) count() int {
	r.mu.Lock()
	defer r.mu.Unlock()
	return r.calls
}

func (r *orderedRPC) Call(ctx context.Context, method string, params, response any) error {
	r.mu.Lock()
	r.methods = append(r.methods, method)
	r.mu.Unlock()
	// A resumed session keeps its ID.
	if method == "session/resume" || method == "thread/resume" {
		p := params.(map[string]any)
		id, _ := p["sessionId"].(string)
		if thread, ok := p["threadId"].(string); ok {
			id = thread
		}
		data, _ := json.Marshal(map[string]any{"thread": map[string]any{"id": id, "turns": []any{}}})
		return json.Unmarshal(data, response)
	}
	if method != "session/new" && method != "thread/start" {
		return errors.New("unexpected method " + method)
	}
	r.mu.Lock()
	r.calls++
	n, gate := r.calls, r.gates[r.calls]
	prefix, honor, failure := r.prefix, r.honor[r.calls], r.fail[r.calls]
	r.mu.Unlock()
	r.entered <- n
	if gate != nil {
		var done <-chan struct{}
		if honor {
			done = ctx.Done()
		}
		select {
		case <-gate:
		case <-done:
			return ctx.Err()
		}
	}
	if failure != nil {
		return failure
	}
	if prefix == "" {
		prefix = "s"
	}
	id := fmt.Sprintf("%s%d", prefix, n)
	data, _ := json.Marshal(map[string]any{"sessionId": id, "thread": map[string]any{"id": id, "turns": []any{}}})
	return json.Unmarshal(data, response)
}
func (r *orderedRPC) Notify(string, any) error         { return nil }
func (r *orderedRPC) Handle(string, func(rpc.Message)) {}
func (r *orderedRPC) Done() <-chan struct{}            { return nil }
func (r *orderedRPC) Close() error                     { return nil }

type discardDriver interface {
	OpenSession(ctx context.Context, key, mode string) (driver.Session, error)
	Discard(string) error
}

func openAsync(d discardDriver, key string) chan driver.Session {
	done := make(chan driver.Session, 1)
	go func() {
		s, _ := d.OpenSession(context.Background(), key, "full")
		done <- s
	}()
	return done
}

func sessionID(s driver.Session) string {
	switch v := s.(type) {
	case *acpSession:
		return v.id
	case *codexSession:
		return v.id
	}
	return ""
}

// openingAndLive reads the driver's in-memory state of key.
func openingAndLive(d discardDriver, key string) (opening bool, live string) {
	switch v := d.(type) {
	case *ACP:
		v.mu.Lock()
		defer v.mu.Unlock()
		if s := v.live[key]; s != nil {
			live = s.id
		}
		return v.opening[key] != nil, live
	case *Codex:
		v.mu.Lock()
		defer v.mu.Unlock()
		if s := v.live[key]; s != nil {
			live = s.id
		}
		return v.opening[key] != nil, live
	}
	return false, ""
}

func discardDrivers(t *testing.T, r *orderedRPC) map[string]func() (discardDriver, string) {
	return map[string]func() (discardDriver, string){
		"acp": func() (discardDriver, string) {
			sessions, path := savedSessions(t)
			return &ACP{Options: Options{Agent: config.Agent{Runtime: "dsh"}, Sessions: sessions}, client: r}, path
		},
		"codex": func() (discardDriver, string) {
			sessions, path := savedSessions(t)
			return &Codex{Options: Options{Sessions: sessions}, client: r}, path
		},
	}
}

func onDisk(t *testing.T, path, key string) string {
	t.Helper()
	sessions, err := store.OpenSessions(path)
	if err != nil {
		t.Fatal(err)
	}
	m, _ := sessions.Get(key)
	return m.ID
}

// A Discard returns while the open of its key still waits for the runtime. When that open
// succeeds late, its session is neither stored in the mapping file nor made live.
func TestDiscardedOpenThatSucceedsLateIsNotRestored(t *testing.T) {
	for _, name := range []string{"acp", "codex"} {
		t.Run(name, func(t *testing.T) {
			r := newOrderedRPC(1)
			d, path := discardDrivers(t, r)[name]()
			first := openAsync(d, "key")
			<-r.entered
			start := time.Now()
			if err := d.Discard("key"); err != nil {
				t.Fatal(err)
			}
			if elapsed := time.Since(start); elapsed > 100*time.Millisecond {
				t.Fatal("Discard waited for the open", elapsed)
			}
			r.release(1)
			// The turn whose open was discarded opens the key again and gets a new session.
			if s := <-first; sessionID(s) != "s2" {
				t.Fatal("the discarded session was used", sessionID(s))
			}
			if id := onDisk(t, path, "key"); id != "s2" {
				t.Fatal("the discarded session was stored in the mapping file", id)
			}
			if opening, live := openingAndLive(d, "key"); opening || live != "s2" {
				t.Fatal("the discarded session became live", opening, live)
			}
		})
	}
}

// A new open after the Discard does not join the old one. When the new one finishes first, the
// late old one neither replaces it nor removes its record.
func TestOpenAfterDiscardIsIndependentOfTheLateOldOpen(t *testing.T) {
	for _, name := range []string{"acp", "codex"} {
		t.Run(name, func(t *testing.T) {
			r := newOrderedRPC(1, 2)
			d, path := discardDrivers(t, r)[name]()
			old := openAsync(d, "key")
			<-r.entered
			if err := d.Discard("key"); err != nil {
				t.Fatal(err)
			}
			fresh := openAsync(d, "key")
			if n := <-r.entered; n != 2 {
				t.Fatal("the new open joined the discarded one")
			}
			// Another key opens at once while both opens of "key" wait.
			if s, err := d.OpenSession(context.Background(), "other", "full"); err != nil || sessionID(s) != "s3" {
				t.Fatal(err)
			}
			<-r.entered
			r.release(2)
			if s := <-fresh; sessionID(s) != "s2" {
				t.Fatal(sessionID(s))
			}
			r.release(1)
			if s := <-old; sessionID(s) != "s2" {
				t.Fatal("the old open did not end on the current session", sessionID(s))
			}
			if id := onDisk(t, path, "key"); id != "s2" {
				t.Fatal("the late old open replaced the mapping", id)
			}
			if opening, live := openingAndLive(d, "key"); opening || live != "s2" {
				t.Fatal(opening, live)
			}
			if id := onDisk(t, path, "other"); id != "s3" {
				t.Fatal("the other key lost its session", id)
			}
		})
	}
}

// Pi runs each session in its own process. An open discarded while it waits for readiness and
// confirmed late stores nothing and leaves no session; another key's process keeps running.
func TestDiscardedPiOpenThatSucceedsLateIsNotRestored(t *testing.T) {
	p, path := piTestDriver(t)
	other := openPiTestSession(t, p, "other", "full")
	gate := filepath.Join(t.TempDir(), "ready")
	normal := p.Environment
	p.mu.Lock()
	p.Environment = append(append([]string{}, normal...), "DUOFOLK_PI_READY_GATE="+gate)
	p.mu.Unlock()
	done := make(chan error, 1)
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	go func() { _, err := p.OpenSession(ctx, "key", "full"); done <- err }()
	deadline := time.Now().Add(2 * time.Second)
	for {
		p.mu.Lock()
		opening := p.opening["key"] != nil
		p.mu.Unlock()
		if opening {
			break
		}
		if time.Now().After(deadline) {
			t.Fatal("the open did not start")
		}
		time.Sleep(time.Millisecond)
	}
	if err := p.Discard("key"); err != nil {
		t.Fatal(err)
	}
	// The turn opens the key again; with the gate open both the old and the new process answer.
	if err := os.WriteFile(gate, nil, 0600); err != nil {
		t.Fatal(err)
	}
	if err := <-done; err != nil {
		t.Fatal(err)
	}
	p.mu.Lock()
	current := p.sessions["key"]
	p.mu.Unlock()
	if current == nil || onDisk(t, path, "key") != current.id {
		t.Fatal("the key must hold the session opened after the Discard")
	}
	if exited(other.process) || exited(current.process) {
		t.Fatal("a process that is still in use was closed")
	}
}
