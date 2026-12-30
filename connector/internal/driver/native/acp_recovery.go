package native

import (
	"context"
	"encoding/json"
	"errors"
	"strings"
	"time"

	"github.com/SPX-Riddle/duofolk/connector/internal/driver"
	"github.com/SPX-Riddle/duofolk/connector/internal/rpc"
	"github.com/SPX-Riddle/duofolk/connector/internal/store"
)

// Kimi releases an idle writer after three seconds. Bound the wait even
// when the desktop keeps using it. Other contexts share neither this wait nor the lease.
const maxWriterWaits = 2

func waitWriter(ctx context.Context) error {
	timer := time.NewTimer(busyRetryWait)
	defer timer.Stop()
	select {
	case <-timer.C:
		return nil
	case <-ctx.Done():
		return ctx.Err()
	}
}

func kimiRejection(err error) string {
	var e *rpc.Error
	if !errors.As(err, &e) || e.Code != -32600 {
		return ""
	}
	var data struct{ Code string }
	lenient(e.Data, &data)
	return data.Code
}

// During restore (before any input), DSH and Kimi report ownership in
// error.data.details. Never use a text match to retry a submitted prompt.
func writerOccupied(profile string, err error) bool {
	var e *rpc.Error
	if !errors.As(err, &e) {
		return false
	}
	var d struct{ Details string }
	lenient(e.Data, &d)
	switch profile {
	case "kimi":
		return kimiRejection(err) == "session.occupied" || strings.Contains(d.Details, "in use by another Kimi Code CLI instance")
	case "dsh":
		return strings.Contains(d.Details, "already owned by an active write handle")
	case "vibe":
		return e.Code == -31002 && strings.Contains(e.Message, "Session is already open")
	}
	return false
}

func restoreACP(ctx context.Context, o Options, started acpStarted, profile acpProfile, params map[string]any, raw *json.RawMessage) error {
	var err error
	for attempt := 0; ; attempt++ {
		if ctx.Err() != nil {
			return ctx.Err()
		}
		if !profile.Hooks.RestoreByKey && started.resume {
			err = acpCall(ctx, started.client, "session/resume", params, raw)
		} else {
			err = &rpc.Error{Code: -32601, Message: "resume unsupported"}
		}
		if started.load && RuntimeRejected(err) && !writerOccupied(profile.ID, err) {
			err = acpCall(ctx, started.client, "session/load", params, raw)
		}
		if !writerOccupied(profile.ID, err) || attempt == maxWriterWaits {
			if RuntimeRejected(err) {
				o.recovery("restore rejected", "start fresh")
			}
			if err == nil && attempt > 0 {
				o.recovery("writer released", "restored")
			}
			return err
		}
		if attempt == 0 {
			o.recovery("writer occupied", "wait for release")
		}
		if err = waitWriter(ctx); err != nil {
			return err
		}
	}
}

// A plain resume returns Kimi's cached, stale handle. Close only this
// session before restoring it. Reapply the permission mode before retrying.
func (s *acpSession) reopenKimi(ctx context.Context) error {
	if s.logRecovery != nil {
		s.logRecovery("stale handle", "close and restore")
	}
	if err := acpCall(ctx, s.client, "session/close", map[string]string{"sessionId": s.id}, nil); err != nil {
		return err
	}
	if ctx.Err() != nil {
		return ctx.Err()
	}
	method := "session/load"
	if s.canResume {
		method = "session/resume"
	}
	var response acpSessionResponse
	params := map[string]any{"sessionId": s.id, "cwd": s.workdir, "mcpServers": []any{}}
	if err := acpCall(ctx, s.client, method, params, &response); err != nil {
		return err
	}
	if ctx.Err() != nil {
		return ctx.Err()
	}
	response.SessionID = s.id
	_, err := applyMode(ctx, s.client, response, s.profile.Modes[s.mode], s.mode)
	return err
}

var errWriterBusy = errors.New("native session remains occupied")

// Only a pre-launch rejection can reach this path. Never cancel the
// external writer. Keep the original session's Cancel wired to the new turn.
func (s *acpSession) runFresh(ctx context.Context, input driver.Input, events chan<- driver.Event) (driver.Outcome, error) {
	retry, cancel := context.WithCancel(ctx)
	defer cancel()
	s.mu.Lock()
	if s.halted {
		s.mu.Unlock()
		return driver.Outcome{Cancelled: true}, nil
	}
	s.waiting, s.recoverCancel = true, cancel
	s.mu.Unlock()
	defer func() {
		s.mu.Lock()
		s.waiting, s.recoverCancel = false, nil
		s.mu.Unlock()
	}()
	a := s.owner
	a.mu.Lock()
	current := a.live[s.key] == s && a.client == s.client
	started := acpStarted{client: s.client, load: a.load, resume: a.resume, images: a.images}
	o := a.Options
	a.mu.Unlock()
	if !current {
		return driver.Outcome{}, errDiscarded
	}
	o.recovery("writer still occupied", "start fresh")
	old := store.Mapping{ID: s.id, RuntimeKey: s.runtimeKey}
	next, detail, err := a.openSession(retry, o, started, s.key, s.mode, s.generation, &old)
	if err != nil {
		return driver.Outcome{}, err
	}
	a.mu.Lock()
	if a.live[s.key] != s || a.client != s.client {
		a.mu.Unlock()
		return driver.Outcome{}, errDiscarded
	}
	a.live[s.key], a.detail = next, detail
	a.sessions.Delete(s.id)
	a.sessions.Store(next.id, next)
	a.mu.Unlock()
	if retry.Err() != nil {
		return driver.Outcome{}, retry.Err()
	}
	out, err := next.run(retry, input, events)
	if err != nil && retry.Err() == nil {
		a.forget(next, notLoggedIn(err))
	}
	return out, err
}
