package daemon

import (
	"context"
	"errors"
	"io"
	"log/slog"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/SPX-Riddle/duofolk/connector/internal/config"
	"github.com/SPX-Riddle/duofolk/connector/internal/control"
	"github.com/SPX-Riddle/duofolk/connector/internal/driver"
	"github.com/SPX-Riddle/duofolk/connector/internal/engine"
)

type idleDriver struct{}

func (idleDriver) Start(context.Context) (driver.Info, error) { return driver.Info{}, nil }
func (idleDriver) Stop(context.Context) error                 { return nil }
func (idleDriver) Discard(string) error                       { return nil }
func (idleDriver) OpenSession(context.Context, string, string) (driver.Session, error) {
	return nil, errors.New("unexpected turn")
}

func TestAutomaticUpdateWaitsForIdleAndDoesNotRetainForce(t *testing.T) {
	home := t.TempDir()
	c, err := config.Initialize(home, "https://example.invalid")
	if err != nil {
		t.Fatal(err)
	}
	var now atomic.Int64
	now.Store(time.Now().UnixNano())
	e := engine.New(context.Background(), idleDriver{}, nil, nil, engine.Options{
		Now: func() time.Time { return time.Unix(0, now.Load()) },
	})
	defer e.Close()
	stages, installs := 0, 0
	d := &Daemon{Home: home, logger: slog.New(slog.NewTextHandler(io.Discard, nil)),
		units:       map[string]*unit{"1": {engine: e}},
		StageUpdate: func(context.Context) (bool, error) { stages++; return true, nil },
		Action: func(_ context.Context, r control.Request) error {
			if r.Action != "update" {
				t.Fatal(r.Action)
			}
			installs++
			return nil
		},
	}
	state := updateState{}
	d.checkUpdate(context.Background(), &state, true, false)
	if stages != 1 || installs != 0 {
		t.Fatal("ordinary update must stage but wait for ten minutes of inactivity")
	}
	d.checkUpdate(context.Background(), &state, true, true)
	if installs != 1 {
		t.Fatal("required update must bypass inactivity")
	}
	d.checkUpdate(context.Background(), &state, true, false)
	if installs != 1 {
		t.Fatal("previous forced update leaked into a later ordinary update")
	}
	now.Add(int64(10 * time.Minute))
	d.checkUpdate(context.Background(), &state, false, false)
	if installs != 2 {
		t.Fatal("staged ordinary update did not run after inactivity")
	}
	c.AutoUpdate = false
	if err := config.Save(home, c); err != nil {
		t.Fatal(err)
	}
	before := stages
	d.checkUpdate(context.Background(), &state, true, true)
	if stages != before || installs != 2 {
		t.Fatal("disabled automatic updates must not stage or install")
	}
	c.AutoUpdate = true
	if err := config.Save(home, c); err != nil {
		t.Fatal(err)
	}
	// A disabled-period 4004 must not authorize an unrelated later update.
	if state.forced {
		t.Fatal("disabled update request retained force")
	}
}

func TestAutomaticUpdateRetriesSchedulingAndRespectsOtherActions(t *testing.T) {
	home := t.TempDir()
	if _, err := config.Initialize(home, "https://example.invalid"); err != nil {
		t.Fatal(err)
	}
	calls := 0
	d := &Daemon{Home: home, logger: slog.New(slog.NewTextHandler(io.Discard, nil)),
		StageUpdate: func(context.Context) (bool, error) { return true, nil },
		Action: func(context.Context, control.Request) error {
			calls++
			if calls == 1 {
				return errors.New("supervisor temporarily unavailable")
			}
			return nil
		},
		scheduling: true,
	}
	state := updateState{}
	d.checkUpdate(context.Background(), &state, true, true)
	if calls != 0 {
		t.Fatal("update overlapped another maintenance action")
	}
	d.scheduling = false
	d.checkUpdate(context.Background(), &state, false, false)
	if calls != 1 || !state.pending {
		t.Fatal("failed scheduling lost the pending update")
	}
	d.checkUpdate(context.Background(), &state, false, false)
	if calls != 2 || state.pending || state.forced {
		t.Fatal("successful retry did not clear the update request")
	}
}

// The update job stops this service, so the scheduling call can fail with the daemon already stopping;
// that is the update starting, not a failure worth an error in the log (2026-11-26, ISSUE-018).
func TestAutomaticUpdateInterruptedByItsOwnStopLogsNoError(t *testing.T) {
	home := t.TempDir()
	if _, err := config.Initialize(home, "https://example.invalid"); err != nil {
		t.Fatal(err)
	}
	var logs strings.Builder
	ctx, stop := context.WithCancel(context.Background())
	d := &Daemon{Home: home, logger: slog.New(slog.NewTextHandler(&logs, nil)),
		StageUpdate: func(context.Context) (bool, error) { return true, nil },
		Action: func(context.Context, control.Request) error {
			stop()
			return errors.New("connection closed")
		},
	}
	state := updateState{}
	d.checkUpdate(ctx, &state, true, true)
	if strings.Contains(logs.String(), "level=ERROR") {
		t.Fatal("a stop caused by the update was logged as a failure", logs.String())
	}
}
