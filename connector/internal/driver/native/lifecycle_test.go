package native

import (
	"context"
	"errors"
	"os"
	"sync/atomic"
	"testing"
	"time"

	"github.com/SPX-Riddle/duofolk/connector/internal/config"
	"github.com/SPX-Riddle/duofolk/connector/internal/driver"
	"github.com/SPX-Riddle/duofolk/connector/internal/store"
)

// heldWrites makes the next write of the mapping file wait until release is called; writing
// reports that it started.
type heldWrites struct {
	armed   atomic.Bool
	writing chan struct{}
	gate    chan struct{}
}

func holdNextWrite(sessions *store.Sessions) *heldWrites {
	h := &heldWrites{writing: make(chan struct{}, 1), gate: make(chan struct{})}
	h.armed.Store(true)
	sessions.Write = func(path string, data []byte, perm os.FileMode) error {
		if h.armed.CompareAndSwap(true, false) {
			h.writing <- struct{}{}
			<-h.gate
		}
		return store.AtomicWrite(path, data, perm)
	}
	return h
}

func (h *heldWrites) release() { close(h.gate) }

type lifecycleDriver interface {
	discardDriver
	Stop(context.Context) error
}

// lifecycleDrivers build an ACP and a Codex driver on r, already started, with a mapping for the
// key "context" from an earlier lifecycle.
func lifecycleDrivers(t *testing.T) map[string]func(r *orderedRPC) (lifecycleDriver, *store.Sessions, string) {
	return map[string]func(r *orderedRPC) (lifecycleDriver, *store.Sessions, string){
		"acp": func(r *orderedRPC) (lifecycleDriver, *store.Sessions, string) {
			sessions, path := savedSessions(t)
			return &ACP{Options: Options{Agent: config.Agent{Runtime: "dsh"}, Sessions: sessions}, client: r, resume: true}, sessions, path
		},
		"codex": func(r *orderedRPC) (lifecycleDriver, *store.Sessions, string) {
			sessions, path := savedSessions(t)
			return &Codex{Options: Options{Sessions: sessions}, client: r}, sessions, path
		},
	}
}

// restart gives a stopped driver a new runtime client, as its next Start would.
func restart(d lifecycleDriver, r *orderedRPC) {
	switch v := d.(type) {
	case *ACP:
		v.mu.Lock()
		v.client, v.resume = r, true
		v.mu.Unlock()
	case *Codex:
		v.mu.Lock()
		v.client = r
		v.mu.Unlock()
	}
}

func within(t *testing.T, limit time.Duration, what string, f func()) {
	t.Helper()
	done := make(chan struct{})
	go func() { f(); close(done) }()
	select {
	case <-done:
	case <-time.After(limit):
		t.Fatal(what)
	}
}

// While the mapping file of one session is being written, a third session starts to open and a
// cached session is still handed out at once: no driver lock waits for the disk.
func TestCachedSessionIsAvailableWhileAMappingIsWritten(t *testing.T) {
	for name, build := range lifecycleDrivers(t) {
		t.Run(name, func(t *testing.T) {
			r := newOrderedRPC()
			d, sessions, path := build(r)
			cached, err := d.OpenSession(context.Background(), "cached", "full")
			if err != nil {
				t.Fatal(err)
			}
			<-r.entered
			held := holdNextWrite(sessions)
			slow := openAsync(d, "slow")
			<-r.entered
			<-held.writing
			third := openAsync(d, "third")
			// The third open then reads the mapping, which waits for the write, but only after it
			// registered its open and released the driver lock. A driver lock held across the
			// mapping lock never shows that state, and the cached open below then waits too.
			waitRegistered(d, "third")
			within(t, 200*time.Millisecond, "the cached session waited for a mapping write", func() {
				s, err := d.OpenSession(context.Background(), "cached", "full")
				if err != nil || s != cached {
					t.Error("the cached session was not handed out", err)
				}
			})
			held.release()
			if s := <-slow; sessionID(s) != "s2" {
				t.Fatal("slow", sessionID(s))
			}
			<-r.entered
			if s := <-third; sessionID(s) != "s3" {
				t.Fatal("third", sessionID(s))
			}
			for key, id := range map[string]string{"cached": "s1", "slow": "s2", "third": "s3"} {
				if got := onDisk(t, path, key); got != id {
					t.Fatalf("mapping of %s = %q, want %q", key, got, id)
				}
			}
		})
	}
}

// A Discard during the write of its key's mapping removes what the write stored, and the turn
// waiting for that open gets a new session, never the discarded one.
func TestDiscardDuringAMappingWriteWins(t *testing.T) {
	for name, build := range lifecycleDrivers(t) {
		t.Run(name, func(t *testing.T) {
			r := newOrderedRPC()
			d, sessions, path := build(r)
			held := holdNextWrite(sessions)
			before := sessions.Generation("key")
			first := openAsync(d, "key")
			<-r.entered
			<-held.writing
			discarded := make(chan error, 1)
			go func() { discarded <- d.Discard("key") }()
			// Discard ends the key's generation before it waits for the write.
			deadline := time.Now().Add(time.Second)
			for sessions.Generation("key") == before && time.Now().Before(deadline) {
				time.Sleep(time.Millisecond)
			}
			held.release()
			if err := <-discarded; err != nil {
				t.Fatal(err)
			}
			if s := <-first; sessionID(s) == "s1" {
				t.Fatal("the discarded session was handed out")
			}
			if got := onDisk(t, path, "key"); got == "s1" {
				t.Fatal("the discarded mapping came back")
			}
			if opening, live := openingAndLive(d, "key"); opening || live == "s1" {
				t.Fatal(opening, live)
			}
		})
	}
}

// An open that the runtime answers only after Stop returns gives no session and stores no
// mapping. The mapping of an earlier lifecycle stays and resumes in the next one.
func TestOpenOvertakenByStopGivesNoSession(t *testing.T) {
	for name, build := range lifecycleDrivers(t) {
		t.Run(name, func(t *testing.T) {
			r := newOrderedRPC(1)
			d, _, path := build(r)
			result := make(chan error, 1)
			go func() {
				s, err := d.OpenSession(context.Background(), "key", "full")
				if s != nil {
					err = errors.New("the stopped session " + sessionID(s) + " was handed out")
				}
				result <- err
			}()
			<-r.entered
			if err := d.Stop(context.Background()); err != nil {
				t.Fatal(err)
			}
			r.release(1)
			if err := <-result; !errors.Is(err, errStopped) {
				t.Fatal(err)
			}
			if got := onDisk(t, path, "key"); got != "" {
				t.Fatal("the stopped open stored its mapping", got)
			}
			if opening, live := openingAndLive(d, "key"); opening || live != "" {
				t.Fatal(opening, live)
			}
			if got := onDisk(t, path, "context"); got != "original-thread" {
				t.Fatal("Stop removed the mapping of an earlier session", got)
			}
			next := newOrderedRPC()
			next.prefix = "n"
			restart(d, next)
			s, err := d.OpenSession(context.Background(), "context", "full")
			if err != nil || sessionID(s) != "original-thread" {
				t.Fatal("the next lifecycle did not resume the stored session", err, sessionID(s))
			}
		})
	}
}

// After Stop and a new start, the new lifecycle's open of a key finishes first; the old one,
// answered later, neither replaces its session nor its mapping, nor removes its record.
func TestOldOpenAfterRestartDoesNotReplaceTheNewSession(t *testing.T) {
	for name, build := range lifecycleDrivers(t) {
		t.Run(name, func(t *testing.T) {
			old := newOrderedRPC(1)
			d, _, path := build(old)
			result := make(chan driver.Session, 1)
			go func() { s, _ := d.OpenSession(context.Background(), "key", "full"); result <- s }()
			<-old.entered
			if err := d.Stop(context.Background()); err != nil {
				t.Fatal(err)
			}
			next := newOrderedRPC()
			next.prefix = "n"
			restart(d, next)
			fresh, err := d.OpenSession(context.Background(), "key", "full")
			if err != nil || sessionID(fresh) != "n1" {
				t.Fatal("the new lifecycle joined the stopped open", err, sessionID(fresh))
			}
			old.release(1)
			if s := <-result; s != nil {
				t.Fatal("the stopped open handed out", sessionID(s))
			}
			if got := onDisk(t, path, "key"); got != "n1" {
				t.Fatal("the old open replaced the mapping", got)
			}
			if opening, live := openingAndLive(d, "key"); opening || live != "n1" {
				t.Fatal(opening, live)
			}
		})
	}
}

// waitRegistered waits, for at most a second, until the driver lock is free and key's open is
// registered. It only tries the lock, so a lock held by an open never blocks the test here.
func waitRegistered(d lifecycleDriver, key string) {
	deadline := time.Now().Add(time.Second)
	for time.Now().Before(deadline) {
		switch v := d.(type) {
		case *ACP:
			if v.mu.TryLock() {
				registered := v.opening[key] != nil
				v.mu.Unlock()
				if registered {
					return
				}
			}
		case *Codex:
			if v.mu.TryLock() {
				registered := v.opening[key] != nil
				v.mu.Unlock()
				if registered {
					return
				}
			}
		}
		time.Sleep(time.Millisecond)
	}
}
