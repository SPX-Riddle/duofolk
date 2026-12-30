package native

import (
	"context"
	"errors"
	"testing"
	"time"

	"github.com/SPX-Riddle/duofolk/connector/internal/driver"
)

// A Stop is never turned into an expired step, even when the step's own context ended too: a
// waiter with time left must not retry it. Any other failure after the context ended is expired.
func TestFlightKeepsAStopOverAnExpiredContext(t *testing.T) {
	expired, cancel := context.WithCancel(context.Background())
	cancel()
	for name, c := range map[string]struct {
		err   error
		retry bool
		want  error
	}{
		"stopped":           {errStopped, false, errStopped},
		"stopped and more":  {errors.Join(errStopped, errors.New("process killed")), false, errStopped},
		"converted failure": {errors.New("not logged in"), true, context.Canceled},
		"context error":     {context.DeadlineExceeded, true, context.Canceled},
	} {
		t.Run(name, func(t *testing.T) {
			f := newFlight[int]()
			f.finish(expired, 0, c.err)
			_, retry, err := f.wait(context.Background())
			if retry != c.retry || !errors.Is(err, c.want) {
				t.Fatalf("retry=%v err=%v, want retry=%v err=%v", retry, err, c.retry, c.want)
			}
		})
	}
}

// openingOf returns the open in progress for key, read without blocking on the driver lock.
func openingOf(d lifecycleDriver, key string) (waiters int32, ok bool) {
	switch v := d.(type) {
	case *ACP:
		if v.mu.TryLock() {
			defer v.mu.Unlock()
			if f := v.opening[key]; f != nil {
				return f.waiters.Load(), true
			}
		}
	case *Codex:
		if v.mu.TryLock() {
			defer v.mu.Unlock()
			if f := v.opening[key]; f != nil {
				return f.waiters.Load(), true
			}
		}
	}
	return 0, false
}

// waitJoined waits until the open of key has n waiting turns.
func waitJoined(t *testing.T, d lifecycleDriver, key string, n int32) {
	t.Helper()
	deadline := time.Now().Add(5 * time.Second)
	for {
		if waiters, ok := openingOf(d, key); ok && waiters >= n {
			return
		}
		if time.Now().After(deadline) {
			t.Fatal("the turns did not join one open")
		}
		time.Sleep(time.Millisecond)
	}
}

type opened struct {
	s   driver.Session
	err error
}

func openWith(ctx context.Context, d lifecycleDriver, key string) chan opened {
	done := make(chan opened, 1)
	go func() {
		s, err := d.OpenSession(ctx, key, "full")
		done <- opened{s, err}
	}()
	return done
}

// Without a Stop, the open that the first turn's deadline ended is opened again by the turn that
// joined it with time left.
func TestJoinedTurnReopensAfterTheSharedOpenExpired(t *testing.T) {
	for name, build := range lifecycleDrivers(t) {
		t.Run(name, func(t *testing.T) {
			r := newOrderedRPC(1)
			r.honor = map[int]bool{1: true}
			d, _, _ := build(r)
			short, cancel := context.WithTimeout(context.Background(), 300*time.Millisecond)
			defer cancel()
			first := openWith(short, d, "key")
			<-r.entered
			long := openWith(context.Background(), d, "key")
			waitJoined(t, d, "key", 2)
			if got := <-first; !errors.Is(got.err, context.DeadlineExceeded) {
				t.Fatal(got.err)
			}
			if got := <-long; got.err != nil || sessionID(got.s) != "s2" {
				t.Fatal("the turn with time left did not open again", got.err, sessionID(got.s))
			}
		})
	}
}

// The joined turn's retry is under way when Stop comes and a new lifecycle starts. The retry is
// answered late: the old turn gets neither that session nor one of the new lifecycle.
func TestRetryOvertakenByStopStaysInItsLifecycle(t *testing.T) {
	for name, build := range lifecycleDrivers(t) {
		t.Run(name, func(t *testing.T) {
			r := newOrderedRPC(1, 2)
			r.honor = map[int]bool{1: true}
			d, _, path := build(r)
			short, cancel := context.WithTimeout(context.Background(), 300*time.Millisecond)
			defer cancel()
			first := openWith(short, d, "key")
			<-r.entered
			long := openWith(context.Background(), d, "key")
			waitJoined(t, d, "key", 2)
			<-first
			if n := <-r.entered; n != 2 {
				t.Fatal("the joined turn did not retry", n)
			}
			if err := d.Stop(context.Background()); err != nil {
				t.Fatal(err)
			}
			next := newOrderedRPC()
			next.prefix = "n"
			restart(d, next)
			fresh, err := d.OpenSession(context.Background(), "key", "full")
			if err != nil || sessionID(fresh) != "n1" {
				t.Fatal(err, sessionID(fresh))
			}
			r.release(2)
			if got := <-long; !errors.Is(got.err, errStopped) || got.s != nil {
				t.Fatal("the old turn crossed into the new lifecycle:", got.err, sessionID(got.s))
			}
			if got := onDisk(t, path, "key"); got != "n1" {
				t.Fatal(got)
			}
		})
	}
}

// The shared open's deadline ends it only after Stop and a new start; the runtime reports the
// deadline, the old turn with time left still stays out of the new lifecycle.
func TestSharedOpenExpiringAfterStopIsNotRetried(t *testing.T) {
	for name, build := range lifecycleDrivers(t) {
		t.Run(name, func(t *testing.T) {
			r := newOrderedRPC(1)
			r.honor = map[int]bool{1: true}
			d, _, _ := build(r)
			short, cancel := context.WithTimeout(context.Background(), 500*time.Millisecond)
			defer cancel()
			first := openWith(short, d, "key")
			<-r.entered
			long := openWith(context.Background(), d, "key")
			waitJoined(t, d, "key", 2)
			if err := d.Stop(context.Background()); err != nil {
				t.Fatal(err)
			}
			next := newOrderedRPC()
			next.prefix = "n"
			restart(d, next)
			<-first
			if got := <-long; !errors.Is(got.err, errStopped) || got.s != nil {
				t.Fatal("the old turn retried across the Stop:", got.err, sessionID(got.s))
			}
			if n := next.count(); n != 0 {
				t.Fatal("the new runtime was asked for the old turn's session", n)
			}
		})
	}
}

// A turn whose shared open expired retries from the top of its loop. If a Stop came in between,
// that retry must stop there: the lifecycle the turn began in is over. The open is built by hand
// so the Stop falls exactly between the expiry and the retry.
func TestRetryAfterAStopIsRefusedAtTheTopOfTheLoop(t *testing.T) {
	for name, build := range lifecycleDrivers(t) {
		t.Run(name, func(t *testing.T) {
			r := newOrderedRPC()
			d, _, _ := build(r)
			call := newFlight[*acpSession]()
			codexCall := newFlight[*codexSession]()
			switch v := d.(type) {
			case *ACP:
				v.mu.Lock()
				v.opening = map[string]*flight[*acpSession]{"key": call}
				v.mu.Unlock()
			case *Codex:
				v.mu.Lock()
				v.opening = map[string]*flight[*codexSession]{"key": codexCall}
				v.mu.Unlock()
			}
			waiter := openWith(context.Background(), d, "key")
			waitJoined(t, d, "key", 1)
			if err := d.Stop(context.Background()); err != nil {
				t.Fatal(err)
			}
			next := newOrderedRPC()
			next.prefix = "n"
			restart(d, next)
			ended, cancel := context.WithCancel(context.Background())
			cancel()
			call.finish(ended, nil, context.DeadlineExceeded)
			codexCall.finish(ended, nil, context.DeadlineExceeded)
			if got := <-waiter; !errors.Is(got.err, errStopped) || got.s != nil {
				t.Fatal("the retry ran in the next lifecycle:", got.err, sessionID(got.s))
			}
			if n := next.count(); n != 0 {
				t.Fatal("the new runtime opened a session for the old turn", n)
			}
		})
	}
}
