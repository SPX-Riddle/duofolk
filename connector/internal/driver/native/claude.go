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
	resumed           bool
	// started is true once the native session holds a turn: it was resumed or has received one.
	started bool
}

var errClaudeSessionMissing = errors.New("Claude native session is missing")

// Start checks that the CLI is installed and logged in and returns its version.
// The checks run once per Agent configuration; see driver.Driver.
func (c *Claude) Start(ctx context.Context) (driver.Info, error) {
	c.mu.Lock()
	defer c.mu.Unlock()
	if info, ok := c.checked.get(c.Agent); ok {
		return info, nil
	}
	if c.reaperStop == nil {
		c.reaperStop = make(chan struct{})
		go c.reap(c.reaperStop)
	}
	v, err := probeVersion(ctx, "claude", c.Agent.Executable)
	if err != nil {
		return driver.Info{}, err
	}
	info := driver.Info{Version: v, LoggedIn: true}
	if err = claudeLoginCheck(ctx, c.Options); err != nil {
		// A login failure is reported, not cached: the user may log in between two turns.
		return driver.Info{Version: v, LoggedIn: false}, err
	}
	c.checked.put(c.Agent, info)
	return info, nil
}

// OpenSession returns the session for key, starting the runtime process if needed.
func (c *Claude) OpenSession(ctx context.Context, key, mode string) (driver.Session, error) {
	return c.openSession(ctx, key, mode, false)
}

func (c *Claude) openSession(ctx context.Context, key, mode string, fresh bool) (driver.Session, error) {
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.sessions == nil {
		c.sessions = map[string]*claudeSession{}
	}
	for k, s := range c.sessions {
		if !s.busy.Load() && time.Since(time.Unix(0, s.last.Load())) > 10*time.Minute {
			_ = s.process.Close()
			delete(c.sessions, k)
		}
	}
	if s := c.sessions[key]; s != nil {
		if !fresh && s.mode == mode && s.workdir == c.Agent.Workdir {
			select {
			case <-s.process.Done:
			default:
				s.last.Store(time.Now().UnixNano())
				return s, nil
			}
		}
		_ = s.process.Close()
		delete(c.sessions, key)
	}
	mapping, exists := c.Sessions.Get(key)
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
	proc, err := c.start(context.Background(), args, c.Environment)
	if err != nil {
		return nil, err
	}
	s := &claudeSession{
		owner:   c,
		process: proc,
		id:      mapping.ID,
		key:     key,
		resumed: exists,
		started: exists,
		mode:    mode,
		workdir: c.Agent.Workdir,
	}
	s.last.Store(time.Now().UnixNano())
	// A spawned process may reject --resume before initialization. Persist only
	// after system/init, so a failed recovery retains the previous mapping.
	c.sessions[key] = s
	return s, nil
}

// Stop closes every session.
func (c *Claude) Stop(context.Context) error {
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.reaperStop != nil {
		close(c.reaperStop)
		c.reaperStop = nil
	}
	for _, s := range c.sessions {
		_ = s.process.Close()
	}
	c.sessions = map[string]*claudeSession{}
	return nil
}

// Discard closes the process of key's session, which runs only that session.
func (c *Claude) Discard(key string) error {
	c.mu.Lock()
	if s := c.sessions[key]; s != nil {
		_ = s.process.Close()
		delete(c.sessions, key)
	}
	c.mu.Unlock()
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
						if err := s.owner.Sessions.Put(s.key, store.Mapping{ID: s.id}); err != nil {
							_ = s.process.Close()
							return out, err
						}
					}
					out.Model = event.Model
				}
			case "stream_event":
				if event.Event.Delta.Type == "thinking_delta" {
					emit(ctx, events, driver.Event{Kind: driver.Reasoning, Text: event.Event.Delta.Thinking})
				}
				if event.Event.Delta.Type == "text_delta" {
					// stream-json does not identify whether this text is a final
					// answer or a pre-tool draft. Only result.result is public.
					emit(ctx, events, driver.Event{Kind: driver.Working})
				}
				if event.Event.ContentBlock.Type == "tool_use" {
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
			for key, s := range c.sessions {
				if !s.busy.Load() && time.Since(time.Unix(0, s.last.Load())) > 10*time.Minute {
					_ = s.process.Close()
					delete(c.sessions, key)
				}
			}
			c.mu.Unlock()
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
