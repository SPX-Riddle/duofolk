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
// The checks run once per Agent configuration; see driver.Driver.
func (p *Pi) Start(ctx context.Context) (driver.Info, error) {
	p.mu.Lock()
	defer p.mu.Unlock()
	if info, ok := p.checked.get(p.Agent); ok {
		return info, nil
	}
	if p.reaperStop == nil {
		p.reaperStop = make(chan struct{})
		go p.reap(p.reaperStop)
	}
	v, err := probeVersion(ctx, "pi", p.Agent.Executable)
	if err != nil {
		return driver.Info{}, err
	}
	model, err := piLoginCheck(ctx, p.Options)
	if err != nil {
		// A login failure is reported, not cached: the user may log in between two turns.
		return driver.Info{Version: v}, err
	}
	info := driver.Info{Version: v, Model: model, LoggedIn: true}
	p.checked.put(p.Agent, info)
	return info, nil
}

// OpenSession returns the session for key, starting the runtime process if needed.
func (p *Pi) OpenSession(ctx context.Context, key, mode string) (driver.Session, error) {
	p.mu.Lock()
	defer p.mu.Unlock()
	if err := ctx.Err(); err != nil {
		return nil, err
	}
	if p.sessions == nil {
		p.sessions = map[string]*piSession{}
	}
	for k, s := range p.sessions {
		if !s.busy.Load() && time.Since(time.Unix(0, s.last.Load())) > 10*time.Minute {
			_ = s.process.Close()
			delete(p.sessions, k)
		}
	}
	if s := p.sessions[key]; s != nil {
		if s.mode == mode && s.workdir == p.Agent.Workdir {
			select {
			case <-s.process.Done:
			default:
				s.last.Store(time.Now().UnixNano())
				return s, nil
			}
		}
		_ = s.process.Close()
		delete(p.sessions, key)
	}
	mapping, ok := p.Sessions.Get(key)
	if !ok {
		mapping.ID = config.UUID()
	}
	args := []string{"--mode", "rpc", "--session-id", mapping.ID}
	if mode == "restricted" {
		args = append(args, "--tools", "read,grep,find,ls")
	}
	// A session outlives the turn that created it; Stop closes the process.
	proc, err := p.start(context.Background(), args, p.Environment)
	if err != nil {
		return nil, err
	}
	s := &piSession{owner: p, process: proc, id: mapping.ID, mode: mode, workdir: p.Agent.Workdir, started: ok}
	// Starting the OS process is not proof that Pi accepted the session.
	// Preserve the previous mapping until the RPC worker confirms readiness.
	if err = s.waitReady(ctx); err != nil {
		_ = proc.Close()
		return nil, err
	}
	s.last.Store(time.Now().UnixNano())
	if err = p.Sessions.Put(key, store.Mapping{ID: mapping.ID}); err != nil {
		_ = proc.Close()
		return nil, err
	}
	p.sessions[key] = s
	return s, nil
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
	defer p.mu.Unlock()
	if p.reaperStop != nil {
		close(p.reaperStop)
		p.reaperStop = nil
	}
	for _, s := range p.sessions {
		_ = s.process.Close()
	}
	p.sessions = map[string]*piSession{}
	return nil
}

// Discard closes the process of key's session, which runs only that session.
func (p *Pi) Discard(key string) error {
	p.mu.Lock()
	if s := p.sessions[key]; s != nil {
		_ = s.process.Close()
		delete(p.sessions, key)
	}
	p.mu.Unlock()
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
					// A text delta can precede another tool call. Publish only
					// the last assistant message once agent_settled arrives.
					emit(ctx, events, driver.Event{Kind: driver.Working})
				}
			case "tool_execution_start":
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
			for key, s := range p.sessions {
				if !s.busy.Load() && time.Since(time.Unix(0, s.last.Load())) > 10*time.Minute {
					_ = s.process.Close()
					delete(p.sessions, key)
				}
			}
			p.mu.Unlock()
		}
	}
}
