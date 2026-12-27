package native

import (
	"context"
	"encoding/base64"
	"encoding/json"
	"errors"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"github.com/SPX-Riddle/duofolk/connector/internal/config"
	"github.com/SPX-Riddle/duofolk/connector/internal/driver"
	"github.com/SPX-Riddle/duofolk/connector/internal/process"
	"github.com/SPX-Riddle/duofolk/connector/internal/protocol"
	"github.com/SPX-Riddle/duofolk/connector/internal/store"
)

// Claude drives the Claude Code CLI.
type Claude struct {
	reaperStop chan struct{}
	Options
	mu       sync.Mutex
	sessions map[string]*claudeSession
	checked  startCache
	// starting and opening run outside mu; see flight.
	starting   *flight[driver.Info]
	opening    map[string]*flight[*claudeSession]
	generation int
}
type claudeSession struct {
	cancelled         atomic.Bool
	owner             *Claude
	process           *process.Process
	id, mode, workdir string
	last              atomic.Int64
	busy              atomic.Bool
	mu                sync.Mutex
	key               string
	// generation is the mapping generation of key when the session opened; see Sessions.PutIf.
	generation store.Generation
	resumed    bool
	// started is true once the native session holds a turn: it was resumed or has received one.
	started bool
}

var errClaudeSessionMissing = errors.New("Claude native session is missing")

// Start checks that the CLI is installed and logged in and returns its version.
// The checks run once per Agent configuration; see driver.Driver. Concurrent turns share one check.
func (c *Claude) Start(ctx context.Context) (driver.Info, error) {
	lifecycle := -1
	for {
		c.mu.Lock()
		if err := lifecycleOf(&lifecycle, c.generation); err != nil {
			c.mu.Unlock()
			return driver.Info{}, err
		}
		if info, ok := c.checked.get(c.Agent); ok {
			c.mu.Unlock()
			return info, nil
		}
		if c.reaperStop == nil {
			c.reaperStop = make(chan struct{})
			go c.reap(c.reaperStop)
		}
		call := c.starting
		if call == nil {
			call = newFlight[driver.Info]()
			c.starting = call
			opts, started := c.Options, c.generation
			check, done := detach(ctx)
			go func() {
				defer done()
				info, err := claudeCheck(check, opts)
				c.mu.Lock()
				// A check that a Stop overtook neither reports success nor fills the cache of the
				// next lifecycle, and leaves that lifecycle's own check alone.
				if c.generation != started {
					info, err = driver.Info{}, errStopped
				} else {
					c.starting = nil
					if err == nil {
						c.checked.put(opts.Agent, info)
					}
				}
				c.mu.Unlock()
				call.finish(check, info, err)
			}()
		}
		c.mu.Unlock()
		info, retry, err := call.wait(ctx)
		if !retry {
			return info, err
		}
	}
}

func claudeCheck(ctx context.Context, o Options) (driver.Info, error) {
	v, err := probeVersion(ctx, "claude", o.Agent.Executable)
	if err != nil {
		return driver.Info{}, err
	}
	if err = claudeLoginCheck(ctx, o); err != nil {
		// A login failure is reported, not cached: the user may log in between two turns.
		return driver.Info{Version: v, LoggedIn: false}, err
	}
	return driver.Info{Version: v, LoggedIn: true}, nil
}

// OpenSession returns the session for key, starting the runtime process if needed.
func (c *Claude) OpenSession(ctx context.Context, key, mode string) (driver.Session, error) {
	s, err := c.openSession(ctx, key, mode, false)
	if err != nil {
		// A nil *claudeSession in the interface would not compare equal to nil.
		return nil, err
	}
	return s, nil
}

// openSession reuses the live process of key unless fresh asks for a new native session. Processes
// of different keys start at the same time; a second open of the same key waits for the first.
func (c *Claude) openSession(ctx context.Context, key, mode string, fresh bool) (*claudeSession, error) {
	lifecycle := -1
	for {
		c.mu.Lock()
		if err := lifecycleOf(&lifecycle, c.generation); err != nil {
			c.mu.Unlock()
			return nil, err
		}
		closing := c.idleLocked()
		if s := c.sessions[key]; s != nil {
			if !fresh && s.mode == mode && s.workdir == c.Agent.Workdir && !exited(s.process) {
				s.last.Store(time.Now().UnixNano())
				c.mu.Unlock()
				closeAll(closing)
				return s, nil
			}
			closing = append(closing, s.process)
			delete(c.sessions, key)
		}
		call, leader := c.opening[key], false
		if call == nil {
			call, leader = newFlight[*claudeSession](), true
			if c.opening == nil {
				c.opening = map[string]*flight[*claudeSession]{}
			}
			c.opening[key] = call
			opts, generation := c.Options, c.generation
			// Generation takes only the mapping's generation lock, never one held during a write.
			keyGeneration := opts.Sessions.Generation(key)
			go func() {
				s, err := c.spawn(opts, key, mode, fresh, keyGeneration)
				// Everything about the lifecycle and the open is decided under the lock; the process is
				// closed after it, from these decisions only.
				c.mu.Lock()
				stopped := c.generation != generation
				current := !stopped && c.opening[key] == call
				if current {
					delete(c.opening, key)
				}
				if err == nil && current {
					c.sessions[key] = s
				}
				c.mu.Unlock()
				if err == nil && !current {
					_ = s.process.Close()
					s, err = nil, errDiscarded
				}
				// A stopped lifecycle wins over any other end: its waiters must not open again in the next one.
				if stopped {
					s, err = nil, errStopped
				}
				call.finish(context.Background(), s, err)
			}()
		}
		c.mu.Unlock()
		closeAll(closing)
		s, retry, err := call.wait(ctx)
		switch {
		case retry, errors.Is(err, errDiscarded):
		// A recovery joined an open that resumed the session it found missing; open a new one.
		case fresh && !leader && err == nil && s.resumed:
		case err != nil:
			return nil, err
		case s.mode == mode:
			return s, nil
		}
	}
}

// spawn starts the process of a native session. It runs outside c.mu.
func (c *Claude) spawn(o Options, key, mode string, fresh bool, generation store.Generation) (*claudeSession, error) {
	mapping, exists := o.Sessions.Get(key)
	if fresh {
		exists = false
	}
	if !exists {
		mapping.ID = config.UUID()
	}
	args := []string{
		"-p",
		"--input-format",
		"stream-json",
		"--output-format",
		"stream-json",
		"--verbose",
		"--include-partial-messages",
		"--system-prompt-snapshot",
		"off",
	}
	if exists {
		args = append(args, "--resume", mapping.ID)
	} else {
		args = append(args, "--session-id", mapping.ID)
	}
	if mode == "restricted" {
		args = append(args, "--permission-mode", "manual", "--permission-prompts", "host", "--permission-prompt-tool", "stdio")
	} else {
		args = append(args, "--permission-mode", "bypassPermissions")
	}
	// A session outlives the turn that created it; Stop and the reaper close the process.
	proc, err := o.start(context.Background(), args, o.Environment)
	if err != nil {
		return nil, err
	}
	s := &claudeSession{
		owner:      c,
		process:    proc,
		id:         mapping.ID,
		key:        key,
		resumed:    exists,
		started:    exists,
		mode:       mode,
		workdir:    o.Agent.Workdir,
		generation: generation,
	}
	s.last.Store(time.Now().UnixNano())
	// A spawned process may reject --resume before initialization. Persist only
	// after system/init, so a failed recovery retains the previous mapping.
	return s, nil
}

// idleLocked removes the sessions idle for ten minutes and returns their processes to close
// after c.mu is released.
func (c *Claude) idleLocked() []*process.Process {
	if c.sessions == nil {
		c.sessions = map[string]*claudeSession{}
	}
	var idle []*process.Process
	for k, s := range c.sessions {
		if !s.busy.Load() && time.Since(time.Unix(0, s.last.Load())) > 10*time.Minute {
			idle = append(idle, s.process)
			delete(c.sessions, k)
		}
	}
	return idle
}

// Stop closes every session.
func (c *Claude) Stop(context.Context) error {
	c.mu.Lock()
	c.generation++
	if c.reaperStop != nil {
		close(c.reaperStop)
		c.reaperStop = nil
	}
	closing := []*process.Process{}
	for _, s := range c.sessions {
		closing = append(closing, s.process)
	}
	c.sessions = map[string]*claudeSession{}
	c.starting, c.opening = nil, nil
	// The next lifecycle checks the runtime again.
	c.checked = startCache{}
	c.mu.Unlock()
	if c.Sessions != nil {
		c.Sessions.Invalidate()
	}
	closeAll(closing)
	return nil
}

// Discard closes the process of key's session, which runs only that session.
func (c *Claude) Discard(key string) error {
	c.mu.Lock()
	s := c.sessions[key]
	delete(c.sessions, key)
	delete(c.opening, key)
	c.mu.Unlock()
	if s != nil {
		_ = s.process.Close()
	}
	return c.Sessions.Delete(key)
}
func (s *claudeSession) Run(ctx context.Context, input driver.Input, events chan<- driver.Event) (driver.Outcome, error) {
	out, err := s.run(ctx, input, events)
	if !errors.Is(err, errClaudeSessionMissing) || !s.resumed || s.owner == nil {
		return out, err
	}
	next, err := s.owner.openSession(ctx, s.key, s.mode, true)
	if err != nil {
		return out, err
	}
	return next.Run(ctx, input, events)
}

func (s *claudeSession) run(ctx context.Context, input driver.Input, events chan<- driver.Event) (driver.Outcome, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.busy.Store(true)
	s.cancelled.Store(false)
	defer func() { s.last.Store(time.Now().UnixNano()); s.busy.Store(false) }()
	content := []map[string]any{{"type": "text", "text": input.Text(!s.started)}}
	for _, path := range input.Images {
		b, mime, err := imageData(path)
		if err != nil {
			return driver.Outcome{}, err
		}
		content = append(
			content,
			map[string]any{
				"type":   "image",
				"source": map[string]string{"type": "base64", "media_type": mime, "data": base64.StdEncoding.EncodeToString(b)},
			},
		)
	}
	b, _ := json.Marshal(map[string]any{"type": "user", "session_id": s.id, "message": map[string]any{"role": "user", "content": content}})
	if err := s.process.Write(b); err != nil {
		return driver.Outcome{}, err
	}
	s.started = true
	out := driver.Outcome{}
	// The reply is the last assistant message; see draft.
	var reply draft
	denied := false
	var permissionDeadline <-chan time.Time
	var permissionTimer *time.Timer
	defer func() {
		if permissionTimer != nil {
			permissionTimer.Stop()
		}
	}()
	for {
		select {
		case <-permissionDeadline:
			_ = s.process.Close()
			return out, protocol.Fail("PERMISSION_DENIED", "runtime requested unattended approval")
		case <-ctx.Done():
			return out, s.stop(ctx.Err())
		case raw, ok := <-s.process.Lines:
			if !ok {
				return out, protocol.Fail("RUNTIME_CRASHED", "Claude process exited")
			}
			var event struct {
				Type      string   `json:"type"`
				Subtype   string   `json:"subtype"`
				Model     string   `json:"model"`
				Result    string   `json:"result"`
				IsError   bool     `json:"is_error"`
				Errors    []string `json:"errors"`
				RequestID string   `json:"request_id"`
				Event     struct {
					Type         string                                `json:"type"`
					Delta        struct{ Type, Text, Thinking string } `json:"delta"`
					ContentBlock struct {
						Type string `json:"type"`
					} `json:"content_block"`
				} `json:"event"`
				Message struct {
					Content json.RawMessage `json:"content"`
				} `json:"message"`
			}
			if json.Unmarshal(raw, &event) != nil {
				continue
			}
			switch event.Type {
			case "system":
				if event.Subtype == "init" {
					if s.owner != nil {
						// A Discard since the open means this session is no longer the key's.
						stored, err := s.owner.Sessions.PutIf(s.key, store.Mapping{ID: s.id}, s.generation)
						if err == nil && !stored {
							err = errDiscarded
						}
						if err != nil {
							_ = s.process.Close()
							return out, err
						}
					}
					out.Model = event.Model
				}
			case "stream_event":
				if event.Event.Type == "message_start" {
					_ = reply.retire(ctx, events)
				}
				if event.Event.Delta.Type == "thinking_delta" {
					emit(ctx, events, driver.Event{Kind: driver.Reasoning, Text: event.Event.Delta.Thinking})
				}
				if event.Event.Delta.Type == "text_delta" {
					// Streamed as it comes; a later tool call or message retires it, and the
					// reply is result.result.
					reply.add(ctx, events, event.Event.Delta.Text)
				}
				if event.Event.ContentBlock.Type == "tool_use" {
					_ = reply.retire(ctx, events)
					emit(ctx, events, driver.Event{Kind: driver.Tool, Phase: driver.ToolStart})
				}
			case "user":
				// Tool results come back as a user message, one block per finished tool.
				for range toolResults(event.Message.Content) {
					emit(ctx, events, driver.Event{Kind: driver.Tool, Phase: driver.ToolEnd})
				}
			case "control_request":
				response, _ := json.Marshal(
					map[string]any{
						"type": "control_response",
						"response": map[string]any{
							"subtype":    "success",
							"request_id": event.RequestID,
							"response":   map[string]any{"behavior": "deny", "message": "No unattended approvals", "interrupt": true},
						},
					},
				)
				_ = s.process.Write(response)
				denied = true
				if permissionTimer == nil {
					permissionTimer = time.NewTimer(5 * time.Second)
					permissionDeadline = permissionTimer.C
				}
				_ = s.Cancel(context.Background())
			case "result":
				if denied {
					return out, protocol.Fail("PERMISSION_DENIED", "runtime requested unattended approval")
				}
				if s.cancelled.Load() {
					out.Cancelled = true
					return out, nil
				}
				out.Text = event.Result
				// A turn that ended after a tool without new text has no reply, whatever result repeats.
				if reply.superseded() && !event.IsError {
					out.Text = ""
				}
				if event.IsError {
					for _, message := range event.Errors {
						if strings.HasPrefix(message, "No conversation found with session ID: ") {
							return out, errClaudeSessionMissing
						}
					}
					text := strings.Join(event.Errors, "\n")
					if text == "" {
						text = event.Result
					}
					return out, protocol.Fail("RUNTIME_CRASHED", text)
				}
				return out, nil
			}
		}
	}
}
func (s *claudeSession) Cancel(context.Context) error {
	s.cancelled.Store(true)
	b, _ := json.Marshal(
		map[string]any{"type": "control_request", "request_id": config.ID(), "request": map[string]string{"subtype": "interrupt"}},
	)
	return s.process.Write(b)
}

// stop interrupts the running turn and waits for Claude to end it. Claude's own interrupt ends the
// commands the turn started; killing the process instead leaves them running, outside its process group.
func (s *claudeSession) stop(cause error) error {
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
				var event struct {
					Type string `json:"type"`
				}
				if json.Unmarshal(raw, &event) == nil && event.Type == "result" {
					return cause
				}
			}
		}
	}
	_ = s.process.Close()
	return errors.Join(cause, driver.ErrStopUnconfirmed)
}

// Configure applies a changed Agent configuration; the next Start checks the runtime again.
func (c *Claude) Configure(agent config.Agent) { c.mu.Lock(); defer c.mu.Unlock(); c.Agent = agent }

func (c *Claude) reap(stop <-chan struct{}) {
	ticker := time.NewTicker(time.Minute)
	defer ticker.Stop()
	for {
		select {
		case <-stop:
			return
		case <-ticker.C:
			c.mu.Lock()
			idle := c.idleLocked()
			c.mu.Unlock()
			closeAll(idle)
		}
	}
}

func toolResults(content json.RawMessage) []struct{} {
	var blocks []struct {
		Type string `json:"type"`
	}
	if json.Unmarshal(content, &blocks) != nil {
		return nil
	}
	results := []struct{}{}
	for _, block := range blocks {
		if block.Type == "tool_result" {
			results = append(results, struct{}{})
		}
	}
	return results
}
