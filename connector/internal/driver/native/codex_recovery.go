package native

import (
	"context"
	"errors"
	"strings"
	"time"

	"github.com/SPX-Riddle/duofolk/connector/internal/rpc"
	"github.com/SPX-Riddle/duofolk/connector/internal/store"
)

type threadReply struct {
	Thread struct {
		ID    string
		Turns []struct{ ID, Status string }
	}
	Model string
}

func (r threadReply) endsAt(id string) bool {
	turns := r.Thread.Turns
	if len(turns) == 0 {
		return false
	}
	last := turns[len(turns)-1]
	return id != "" && last.ID == id && last.Status == "completed"
}

func activeWriter(err error) bool {
	var e *rpc.Error
	return errors.As(err, &e) && strings.Contains(e.Message, "already has an active writer")
}

// The bool reports a blank thread. Only a blank thread needs the platform history.
// Resume first to acquire the writer before inspecting its tail. A second client
// may have appended turns and released the lock while the connector was offline.
func restoreThread(ctx context.Context, o Options, client codexRPC, params map[string]any, m store.Mapping, exists bool) (threadReply, bool, error) {
	var r threadReply
	if exists {
		params["threadId"] = m.ID
		err := client.Call(ctx, "thread/resume", params, &r)
		if err != nil && !RuntimeRejected(err) {
			return threadReply{}, false, err
		}
		if err == nil && r.Thread.ID == m.ID {
			if r.endsAt(m.LastTurnID) {
				return r, false, nil
			}
			// An explicitly empty thread can take the first input. An omitted
			// turns field does not prove a pre-upgrade thread was empty.
			if m.LastTurnID == "" && r.Thread.Turns != nil && len(r.Thread.Turns) == 0 {
				return r, true, nil
			}
		}
		reason := "resume rejected"
		if err == nil {
			reason = "history changed"
			if r.Thread.ID == m.ID && m.ID != "" {
				defer releaseThread(ctx, client, m.ID)
			}
		} else if activeWriter(err) {
			reason = "writer occupied"
		}
		if m.LastTurnID != "" && (err == nil || activeWriter(err)) {
			if ctx.Err() != nil {
				return threadReply{}, false, ctx.Err()
			}
			params["lastTurnId"] = m.LastTurnID
			r = threadReply{}
			err = client.Call(ctx, "thread/fork", params, &r)
			if err != nil && !RuntimeRejected(err) {
				return threadReply{}, false, err
			}
			// Older runtimes can silently ignore lastTurnId. Never submit a
			// prompt to a branch that contains the other client's messages.
			if err == nil && r.Thread.ID != "" && r.Thread.ID != m.ID && r.endsAt(m.LastTurnID) {
				o.recovery(reason, "forked at checkpoint")
				return r, false, nil
			}
			if err == nil && r.Thread.ID != "" && r.Thread.ID != m.ID {
				releaseThread(ctx, client, r.Thread.ID)
			}
			delete(params, "lastTurnId")
			reason = "checkpoint unavailable"
		}
		delete(params, "threadId")
		o.recovery(reason, "start fresh")
	}
	if ctx.Err() != nil {
		return threadReply{}, false, ctx.Err()
	}
	r = threadReply{}
	err := client.Call(ctx, "thread/start", params, &r)
	return r, true, err
}

func (s *codexSession) checkpoint(id string) {
	if s.options.Sessions == nil {
		return
	}
	next := s.mapping
	next.LastTurnID = id
	ok, err := s.options.Sessions.ReplaceIf(s.key, s.mapping, next, s.generation)
	if err != nil {
		// The turn already ran. A persistence error must not trigger another run.
		s.options.recovery("checkpoint write failed", "keep completed result")
	} else if ok {
		s.mapping.LastTurnID = id
	}
}

var errThreadUnavailable = errors.New("codex rejected the turn before launch")

func startRejected(err error, id string) bool {
	var e *rpc.Error
	if !errors.As(err, &e) || e.Code != -32600 || id == "" {
		return false
	}
	return e.Message == "thread not found: "+id || e.Message == "thread "+id+" already has an active writer"
}

// A cached thread can be unloaded while the app server stays alive. Reopen
// only for the worker that still owns this key and only once per input.
func (s *codexSession) reopen(ctx context.Context) (*codexSession, error) {
	c := s.owner
	c.mu.Lock()
	current := c.client == s.client && c.live[s.key] == s
	c.mu.Unlock()
	if !current {
		return nil, errDiscarded
	}
	s.options.recovery("cached thread unavailable", "reopen")
	next, err := c.openThread(ctx, s.options, s.client, s.key, s.mode, s.generation, &s.mapping)
	if err != nil {
		return nil, err
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.client != s.client || c.live[s.key] != s {
		return nil, errDiscarded
	}
	c.sessions.Delete(s.id)
	c.sessions.Store(next.id, next)
	c.live[s.key] = next
	return next, nil
}

// Only unsubscribe from threads we actually acquired but chose not to use.
func releaseThread(ctx context.Context, client codexRPC, id string) {
	if ctx.Err() != nil {
		return
	}
	end, cancel := context.WithTimeout(ctx, time.Second)
	defer cancel()
	_ = client.Call(end, "thread/unsubscribe", map[string]string{"threadId": id}, nil)
}
