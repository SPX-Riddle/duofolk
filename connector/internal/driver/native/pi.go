package native

import (
	"context"
	"encoding/base64"
	"encoding/json"
	"errors"
	"sync"
	"sync/atomic"
	"time"

	"github.com/SPX-Riddle/duofolk/connector/internal/config"
	"github.com/SPX-Riddle/duofolk/connector/internal/driver"
	"github.com/SPX-Riddle/duofolk/connector/internal/process"
	"github.com/SPX-Riddle/duofolk/connector/internal/protocol"
	"github.com/SPX-Riddle/duofolk/connector/internal/store"
)

// Pi drives the pi coding agent over its RPC mode.
type Pi struct {
	reaperStop chan struct{}
	Options
	mu       sync.Mutex
	sessions map[string]*piSession
	checked  startCache
	// starting and opening run outside mu; see flight.
	starting   *flight[driver.Info]
	opening    map[string]*flight[*piSession]
	generation int
}
type piSession struct {
	owner             *Pi
	process           *process.Process
	id, mode, workdir string
	last              atomic.Int64
	busy              atomic.Bool
	mu                sync.Mutex
	// started is true once the native session holds a turn: it was resumed or has received one.
	started bool
}

// Start checks the runtime and returns its version.
// The checks run once per Agent configuration; see driver.Driver. Concurrent turns share one check.
func (p *Pi) Start(ctx context.Context) (driver.Info, error) {
	lifecycle := -1
	for {
		p.mu.Lock()
		if err := lifecycleOf(&lifecycle, p.generation); err != nil {
			p.mu.Unlock()
			return driver.Info{}, err
		}
		if info, ok := p.checked.get(p.Agent); ok {
			p.mu.Unlock()
			return info, nil
		}
		if p.reaperStop == nil {
			p.reaperStop = make(chan struct{})
			go p.reap(p.reaperStop)
		}
		call := p.starting
		if call == nil {
			call = newFlight[driver.Info]()
			p.starting = call
			opts, started := p.Options, p.generation
			check, done := detach(ctx)
			go func() {
				defer done()
				info, err := piCheck(check, opts)
				p.mu.Lock()
				// A check that a Stop overtook neither reports success nor fills the cache of the
				// next lifecycle, and leaves that lifecycle's own check alone.
				if p.generation != started {
					info, err = driver.Info{}, errStopped
				} else {
					p.starting = nil
					if err == nil {
						p.checked.put(opts.Agent, info)
					}
				}
				p.mu.Unlock()
				call.finish(check, info, err)
			}()
		}
		p.mu.Unlock()
		info, retry, err := call.wait(ctx)
		if !retry {
			return info, err
		}
	}
}

func piCheck(ctx context.Context, o Options) (driver.Info, error) {
	v, err := probeVersion(ctx, "pi", o.Agent.Executable)
	if err != nil {
		return driver.Info{}, err
	}
	model, err := piLoginCheck(ctx, o)
	if err != nil {
		// A login failure is reported, not cached: the user may log in between two turns.
		return driver.Info{Version: v}, err
	}
	return driver.Info{Version: v, Model: model, LoggedIn: true}, nil
}

// OpenSession returns the session for key, starting the runtime process if needed. Processes of
// different keys start at the same time; a second open of the same key waits for the first.
func (p *Pi) OpenSession(ctx context.Context, key, mode string) (driver.Session, error) {
	lifecycle := -1
	for {
		if err := ctx.Err(); err != nil {
			return nil, err
		}
		p.mu.Lock()
		if err := lifecycleOf(&lifecycle, p.generation); err != nil {
			p.mu.Unlock()
			return nil, err
		}
		if p.sessions == nil {
			p.sessions = map[string]*piSession{}
		}
		closing := p.idleLocked()
		if s := p.sessions[key]; s != nil {
			if s.mode == mode && s.workdir == p.Agent.Workdir && !exited(s.process) {
				s.last.Store(time.Now().UnixNano())
				p.mu.Unlock()
				closeAll(closing)
				return s, nil
			}
			closing = append(closing, s.process)
			delete(p.sessions, key)
		}
		call := p.opening[key]
		if call == nil {
			call = newFlight[*piSession]()
			if p.opening == nil {
				p.opening = map[string]*flight[*piSession]{}
			}
			p.opening[key] = call
			opts, generation := p.Options, p.generation
			// Generation takes only the mapping's generation lock, never one held during a write.
			keyGeneration := opts.Sessions.Generation(key)
			open, done := detach(ctx)
			go func() {
				defer done()
				s, err := p.spawn(open, opts, key, mode, keyGeneration)
				// Everything about the lifecycle and the open is decided under the lock; the process is
				// closed after it, from these decisions only.
				p.mu.Lock()
				stopped := p.generation != generation
				current := !stopped && p.opening[key] == call
				if current {
					delete(p.opening, key)
				}
				if err == nil && current {
					p.sessions[key] = s
				}
				p.mu.Unlock()
				if err == nil && !current {
					_ = s.process.Close()
					s, err = nil, errDiscarded
				}
				// A stopped lifecycle wins over any other end: its waiters must not open again in the next one.
				if stopped {
					s, err = nil, errStopped
				}
				call.finish(open, s, err)
			}()
		}
		p.mu.Unlock()
		closeAll(closing)
		s, retry, err := call.wait(ctx)
		switch {
		case retry, errors.Is(err, errDiscarded):
		case err != nil:
			return nil, err
		case s.mode == mode:
			return s, nil
		}
	}
}

// spawn starts the process of a native session and waits until pi confirms it. It runs outside p.mu.
func (p *Pi) spawn(ctx context.Context, o Options, key, mode string, generation store.Generation) (*piSession, error) {
	mapping, ok := o.Sessions.Get(key)
	if !ok {
		mapping.ID = config.UUID()
	}
	args := []string{"--mode", "rpc", "--session-id", mapping.ID}
	if mode == "restricted" {
		args = append(args, "--tools", "read,grep,find,ls")
	}
	// A session outlives the turn that created it; Stop closes the process.
	proc, err := o.start(context.Background(), args, o.Environment)
	if err != nil {
		return nil, err
	}
	s := &piSession{owner: p, process: proc, id: mapping.ID, mode: mode, workdir: o.Agent.Workdir, started: ok}
	// Starting the OS process is not proof that Pi accepted the session.
	// Preserve the previous mapping until the RPC worker confirms readiness.
	if err = s.waitReady(ctx); err != nil {
		_ = proc.Close()
		return nil, err
	}
	s.last.Store(time.Now().UnixNano())
	stored, err := o.Sessions.PutIf(key, store.Mapping{ID: mapping.ID}, generation)
	if err == nil && !stored {
		err = errDiscarded
	}
	if err != nil {
		_ = proc.Close()
		return nil, err
	}
	return s, nil
}

// idleLocked removes the sessions idle for ten minutes and returns their processes to close
// after p.mu is released.
func (p *Pi) idleLocked() []*process.Process {
	var idle []*process.Process
	for k, s := range p.sessions {
		if !s.busy.Load() && time.Since(time.Unix(0, s.last.Load())) > 10*time.Minute {
			idle = append(idle, s.process)
			delete(p.sessions, k)
		}
	}
	return idle
}

func (s *piSession) waitReady(ctx context.Context) error {
	ctx, cancel := context.WithTimeout(ctx, 30*time.Second)
	defer cancel()
	id := config.ID()
	request, _ := json.Marshal(map[string]string{"type": "get_state", "id": id})
	if err := s.process.Write(request); err != nil {
		return err
	}
	for {
		select {
		case <-ctx.Done():
			return ctx.Err()
		case raw, ok := <-s.process.Lines:
			if !ok {
				return protocol.Fail("RUNTIME_CRASHED", "pi exited before session initialization")
			}
			var state struct {
				Type, ID, Command string
				Success           bool
				Data              struct{ SessionID string }
			}
			if json.Unmarshal(raw, &state) != nil || state.Type != "response" || state.ID != id || state.Command != "get_state" {
				continue
			}
			if !state.Success || state.Data.SessionID != s.id {
				return protocol.Fail("RUNTIME_CRASHED", "pi did not initialize the requested session")
			}
			return ctx.Err()
		}
	}
}

// Stop closes every session.
func (p *Pi) Stop(context.Context) error {
	p.mu.Lock()
	p.generation++
	if p.reaperStop != nil {
		close(p.reaperStop)
		p.reaperStop = nil
	}
	closing := []*process.Process{}
	for _, s := range p.sessions {
		closing = append(closing, s.process)
	}
	p.sessions = map[string]*piSession{}
	p.starting, p.opening = nil, nil
	// The next lifecycle checks the runtime again.
	p.checked = startCache{}
	p.mu.Unlock()
	if p.Sessions != nil {
		p.Sessions.Invalidate()
	}
	closeAll(closing)
	return nil
}

// Discard closes the process of key's session, which runs only that session.
func (p *Pi) Discard(key string) error {
	p.mu.Lock()
	s := p.sessions[key]
	delete(p.sessions, key)
	delete(p.opening, key)
	p.mu.Unlock()
	if s != nil {
		_ = s.process.Close()
	}
	return p.Sessions.Delete(key)
}
func (s *piSession) Run(ctx context.Context, input driver.Input, events chan<- driver.Event) (driver.Outcome, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.busy.Store(true)
	defer func() { s.last.Store(time.Now().UnixNano()); s.busy.Store(false) }()
	request := map[string]any{"type": "prompt", "id": config.ID(), "message": input.Text(!s.started)}
	images := []map[string]string{}
	for _, path := range input.Images {
		b, mime, err := imageData(path)
		if err != nil {
			return driver.Outcome{}, err
		}
		images = append(images, map[string]string{"type": "image", "data": base64.StdEncoding.EncodeToString(b), "mimeType": mime})
	}
	if len(images) > 0 {
		request["images"] = images
	}
	b, _ := json.Marshal(request)
	if err := s.process.Write(b); err != nil {
		return driver.Outcome{}, err
	}
	s.started = true
	out := driver.Outcome{}
	// The reply is the last assistant message; see draft.
	var reply draft
	for {
		select {
		case <-ctx.Done():
			return out, s.stop(ctx.Err())
		case raw, ok := <-s.process.Lines:
			if !ok {
				return out, protocol.Fail("RUNTIME_CRASHED", "pi process exited")
			}
			var event map[string]json.RawMessage
			if json.Unmarshal(raw, &event) != nil {
				continue
			}
			var kind string
			lenient(event["type"], &kind)
			switch kind {
			case "response":
				var response struct {
					Success bool
					Error   string
				}
				lenient(raw, &response)
				if !response.Success {
					return out, protocol.Fail("RUNTIME_NOT_LOGGED_IN", response.Error)
				}
			case "message_update":
				var v struct{ Type, Delta string }
				lenient(event["assistantMessageEvent"], &v)
				switch v.Type {
				case "thinking_delta":
					emit(ctx, events, driver.Event{Kind: driver.Reasoning, Text: v.Delta})
				case "text_delta":
					// Streamed as it comes; a later tool call or message retires it, and the
					// reply is the last assistant message once agent_settled arrives.
					reply.add(ctx, events, v.Delta)
				}
			case "tool_execution_start":
				// The message before the tool is not the reply; a later message replaces it.
				if reply.retire(ctx, events) {
					out.Text = ""
				}
				emit(ctx, events, driver.Event{Kind: driver.Tool, Phase: driver.ToolStart})
			case "tool_execution_end":
				emit(ctx, events, driver.Event{Kind: driver.Tool, Phase: driver.ToolEnd})
			case "message_end":
				var message struct {
					Role         string
					Model        string
					StopReason   string
					ErrorMessage string
					Content      []struct{ Type, Text string }
				}
				lenient(event["message"], &message)
				if message.Role == "assistant" {
					out.Text = ""
					out.Model = message.Model
					for _, part := range message.Content {
						if part.Type == "text" {
							out.Text += part.Text
						}
					}
					if reply.closed {
						_ = reply.retire(ctx, events)
					}
					reply.end(out.Text)
					out.Cancelled = message.StopReason == "aborted"
					if message.StopReason == "error" {
						return out, protocol.Fail("RUNTIME_CRASHED", message.ErrorMessage)
					}
				}
			case "agent_settled":
				return out, nil
			}
		}
	}
}
func (s *piSession) Cancel(context.Context) error { return s.process.Write([]byte(`{"type":"abort"}`)) }

// stop aborts the running turn through pi itself and waits for it to settle; closing the process
// instead would leave the commands of the turn running without a parent. The process holds only
// this session, so an unconfirmed stop closes it.
func (s *piSession) stop(cause error) error {
	if s.Cancel(context.Background()) == nil {
		timer := time.NewTimer(stopConfirmWait)
		defer timer.Stop()
	wait:
		for {
			select {
			case <-timer.C:
				break wait
			case raw, ok := <-s.process.Lines:
				if !ok {
					return cause
				}
				var event struct{ Type string }
				if json.Unmarshal(raw, &event) == nil && event.Type == "agent_settled" {
					return cause
				}
			}
		}
	}
	_ = s.process.Close()
	return errors.Join(cause, driver.ErrStopUnconfirmed)
}
func emit(ctx context.Context, events chan<- driver.Event, event driver.Event) {
	select {
	case events <- event:
	case <-ctx.Done():
	}
}

// Configure applies a changed Agent configuration; the next Start checks the runtime again.
func (p *Pi) Configure(agent config.Agent) { p.mu.Lock(); defer p.mu.Unlock(); p.Agent = agent }

func (p *Pi) reap(stop <-chan struct{}) {
	ticker := time.NewTicker(time.Minute)
	defer ticker.Stop()
	for {
		select {
		case <-stop:
			return
		case <-ticker.C:
			p.mu.Lock()
			idle := p.idleLocked()
			p.mu.Unlock()
			closeAll(idle)
		}
	}
}
