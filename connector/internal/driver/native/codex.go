package native

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"sync"
	"sync/atomic"
	"time"

	"github.com/SPX-Riddle/duofolk/connector/internal/buildinfo"
	"github.com/SPX-Riddle/duofolk/connector/internal/config"
	"github.com/SPX-Riddle/duofolk/connector/internal/driver"
	"github.com/SPX-Riddle/duofolk/connector/internal/protocol"
	"github.com/SPX-Riddle/duofolk/connector/internal/rpc"
	"github.com/SPX-Riddle/duofolk/connector/internal/store"
)

// Codex drives the Codex app server.
type Codex struct {
	sessions sync.Map
	Options
	mu     sync.Mutex
	client codexRPC
	info   driver.Info
	// live holds the thread of each platform context key while the app server is up, so a
	// later turn of the same context resumes nothing; see driver.Driver.
	live map[string]*codexSession
	// stale is set when Configure changed the Agent while the app server was up. The app server
	// is replaced at the next Start that finds no turn in Run, so a running turn is not cut off.
	stale   bool
	running atomic.Int32
}
type codexRPC interface {
	Call(context.Context, string, any, any) error
	Handle(string, func(rpc.Message))
	Done() <-chan struct{}
	Close() error
}
type codexSession struct {
	permissionDenied     atomic.Bool
	denied               chan struct{}
	owner                *Codex
	client               codexRPC
	id, key, mode, model string
	mu                   sync.Mutex
	turn                 string
	// started is false until the first turn reaches a thread that thread/start created.
	started bool
}

// Start starts the app server and returns the runtime version.
func (c *Codex) Start(ctx context.Context) (driver.Info, error) {
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.client != nil {
		select {
		case <-c.client.Done():
		default:
			// Until the turns of the old configuration finish, new turns join that app server.
			if !c.stale || c.running.Load() > 0 {
				return c.info, nil
			}
			_ = c.client.Close()
		}
		c.client = nil
		c.live = nil
	}
	c.stale = false
	version, err := probeVersion(ctx, "codex", c.Agent.Executable)
	if err != nil {
		return driver.Info{}, err
	}
	// The runtime process outlives Start; Stop closes it.
	p, err := c.start(context.Background(), []string{"app-server"}, c.Environment)
	if err != nil {
		return driver.Info{}, err
	}
	client := rpc.New(p, false)
	client.SetRequests(func(m rpc.Message) {
		response, failure := codexRequestRejection(m.Method)
		_ = client.Respond(m, response, failure)
		var p struct {
			ThreadID string `json:"threadId"`
			TurnID   string `json:"turnId"`
		}
		lenient(m.Params, &p)
		if value, ok := c.sessions.Load(p.ThreadID); ok {
			session := value.(*codexSession)
			session.permissionDenied.Store(true)
			select {
			case session.denied <- struct{}{}:
			default:
			}
		}
		if p.ThreadID != "" && p.TurnID != "" {
			go func() {
				stop, cancel := context.WithTimeout(context.Background(), 5*time.Second)
				defer cancel()
				_ = client.Call(stop, "turn/interrupt", map[string]string{"threadId": p.ThreadID, "turnId": p.TurnID}, nil)
			}()
		}
	})
	initialize := map[string]any{
		"clientInfo":   map[string]string{"name": "duofolk-connector", "version": buildinfo.Version},
		"capabilities": map[string]bool{"experimentalApi": true},
	}
	if err = client.Call(ctx, "initialize", initialize, nil); err != nil {
		_ = client.Close()
		return driver.Info{}, err
	}
	_ = client.Notify("initialized", map[string]any{})
	if err = codexLogin(ctx, client); err != nil {
		_ = client.Close()
		return driver.Info{}, err
	}
	c.client = client
	c.info = driver.Info{Version: version, LoggedIn: true}
	return c.info, nil
}

// OpenSession returns the thread for key: the live one when it still matches, else a new or resumed one.
func (c *Codex) OpenSession(ctx context.Context, key, mode string) (driver.Session, error) {
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.client == nil {
		return nil, fmt.Errorf("codex is not started")
	}
	if s := c.live[key]; s != nil && s.client == c.client && s.mode == mode {
		return s, nil
	}
	mapping, exists := c.Sessions.Get(key)
	params := map[string]any{
		"cwd":            c.Agent.Workdir,
		"approvalPolicy": "never",
		"sandbox":        "danger-full-access",
	}
	if mode == "restricted" {
		params["approvalPolicy"] = "untrusted"
		params["sandbox"] = "read-only"
	}
	var response struct {
		Thread struct {
			ID string `json:"id"`
		} `json:"thread"`
		Model string `json:"model"`
	}
	method := "thread/start"
	if exists {
		method = "thread/resume"
		params["threadId"] = mapping.ID
	}
	err := c.client.Call(ctx, method, params, &response)
	if method == "thread/resume" && RuntimeRejected(err) {
		delete(params, "threadId")
		method = "thread/start"
		err = c.client.Call(ctx, "thread/start", params, &response)
	}
	if err != nil {
		return nil, err
	}
	if response.Thread.ID == "" {
		return nil, protocol.Fail("RUNTIME_CRASHED", "codex returned no thread ID")
	}
	if err = c.Sessions.Put(key, store.Mapping{ID: response.Thread.ID}); err != nil {
		return nil, err
	}
	c.info.Model = response.Model
	session := &codexSession{
		owner:   c,
		client:  c.client,
		id:      response.Thread.ID,
		key:     key,
		mode:    mode,
		model:   response.Model,
		denied:  make(chan struct{}, 1),
		started: method == "thread/resume",
	}
	c.sessions.Store(session.id, session)
	if c.live == nil {
		c.live = map[string]*codexSession{}
	}
	c.live[key] = session
	return session, nil
}

// Stop closes the app server.
func (c *Codex) Stop(context.Context) error {
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.client == nil {
		return nil
	}
	err := c.client.Close()
	c.client = nil
	c.live = nil
	c.stale = false
	return err
}

// Discard drops the thread of key. The app server keeps running the Agent's other threads.
func (c *Codex) Discard(key string) error {
	c.mu.Lock()
	delete(c.live, key)
	c.mu.Unlock()
	return c.Sessions.Delete(key)
}

// Run runs one turn. While it runs, Start keeps the app server even if Configure marked it stale.
// A turn that fails, other than by cancellation, drops the thread from live, so the next turn
// resumes or starts it instead of reusing a thread the runtime may have broken.
func (s *codexSession) Run(ctx context.Context, input driver.Input, events chan<- driver.Event) (driver.Outcome, error) {
	if s.owner == nil {
		return s.run(ctx, input, events)
	}
	s.owner.running.Add(1)
	defer s.owner.running.Add(-1)
	out, err := s.run(ctx, input, events)
	if err != nil && ctx.Err() == nil {
		s.owner.forget(s)
	}
	return out, err
}
func (c *Codex) forget(s *codexSession) {
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.live[s.key] == s {
		delete(c.live, s.key)
	}
}
func (s *codexSession) run(ctx context.Context, input driver.Input, events chan<- driver.Event) (driver.Outcome, error) {
	s.permissionDenied.Store(false)
	select {
	case <-s.denied:
	default:
	}
	notifications := make(chan rpc.Message, 256)
	overflow := make(chan struct{}, 1)
	s.client.Handle(s.id, func(m rpc.Message) {
		var p struct {
			ThreadID string `json:"threadId"`
		}
		lenient(m.Params, &p)
		if p.ThreadID != s.id {
			return
		}
		select {
		case notifications <- m:
		default:
			select {
			case overflow <- struct{}{}:
			default:
			}
		}
	})
	defer s.client.Handle(s.id, nil)
	content := []map[string]string{{"type": "text", "text": input.Text(!s.started)}}
	for _, path := range input.Images {
		content = append(content, map[string]string{"type": "localImage", "path": path})
	}
	var response struct {
		Turn struct {
			ID string `json:"id"`
		} `json:"turn"`
	}
	params := map[string]any{"threadId": s.id, "input": content, "approvalPolicy": "never"}
	if s.mode == "restricted" {
		params["approvalPolicy"] = "untrusted"
		params["sandboxPolicy"] = map[string]string{"type": "readOnly"}
	} else {
		params["sandboxPolicy"] = map[string]string{"type": "dangerFullAccess"}
	}
	if err := s.client.Call(ctx, "turn/start", params, &response); err != nil {
		if ctx.Err() != nil {
			// The request may have reached the runtime without a response, leaving a turn this
			// connector cannot address; the thread is given up.
			return driver.Outcome{}, errors.Join(err, driver.ErrStopUnconfirmed)
		}
		return driver.Outcome{}, err
	}
	s.started = true
	s.mu.Lock()
	s.turn = response.Turn.ID
	s.mu.Unlock()
	out := driver.Outcome{Model: s.model}
	phases := map[string]string{}
	bufferBytes := map[string]int{}
	// Some models leave the phase out until the item completes; their deltas wait for it.
	unclassified := map[string]string{}
	tools := map[string]bool{}
	turnTools := map[string]bool{}
	last := ""
	final := ""
	var denialDeadline <-chan time.Time
	var denialTimer *time.Timer
	defer func() {
		if denialTimer != nil {
			denialTimer.Stop()
		}
	}()
	for {
		select {
		case <-s.denied:
			if denialTimer == nil {
				denialTimer = time.NewTimer(5 * time.Second)
				denialDeadline = denialTimer.C
			}
		case <-denialDeadline:
			return out, errors.Join(
				protocol.Fail("PERMISSION_DENIED", "runtime did not finish after approval was denied"),
				s.stopTurn(notifications, response.Turn.ID, turnTools),
			)
		case <-ctx.Done():
			return out, errors.Join(ctx.Err(), s.stopTurn(notifications, response.Turn.ID, turnTools))
		case <-s.client.Done():
			return out, protocol.Fail("RUNTIME_CRASHED", "codex process exited")
		case <-overflow:
			return out, errors.Join(
				protocol.Fail("RUNTIME_CRASHED", "codex event buffer overflow"),
				s.stopTurn(notifications, response.Turn.ID, turnTools),
			)
		case event := <-notifications:
			var p struct {
				ItemID string                                 `json:"itemId"`
				Delta  string                                 `json:"delta"`
				Item   struct{ ID, Type, Phase, Text string } `json:"item"`
				Turn   struct {
					ID, Status string
					Error      json.RawMessage
				} `json:"turn"`
			}
			if json.Unmarshal(event.Params, &p) != nil {
				continue
			}
			switch event.Method {
			case "item/started":
				phases[p.Item.ID] = p.Item.Phase
				if toolItem(p.Item.Type) {
					tools[p.Item.ID] = true
					turnTools[p.Item.ID] = true
					emit(ctx, events, driver.Event{Kind: driver.Tool, Phase: driver.ToolStart})
				}
			case "item/agentMessage/delta":
				bufferBytes[p.ItemID] += len(p.Delta)
				if bufferBytes[p.ItemID] > protocol.MaxFileBytes {
					return out, errors.Join(
						protocol.Fail("MESSAGE_TOO_LONG", "runtime output exceeds buffer limit"),
						s.stopTurn(notifications, response.Turn.ID, turnTools),
					)
				}
				switch phases[p.ItemID] {
				case "final_answer":
					emit(ctx, events, driver.Event{Kind: driver.Text, Text: p.Delta})
				case "commentary":
					emit(ctx, events, driver.Event{Kind: driver.Reasoning, Text: p.Delta})
				case "":
					unclassified[p.ItemID] += p.Delta
				}
			case "item/reasoning/textDelta", "item/reasoning/summaryTextDelta":
				emit(ctx, events, driver.Event{Kind: driver.Reasoning, Text: p.Delta})
			case "item/completed":
				delete(bufferBytes, p.Item.ID)
				delete(phases, p.Item.ID)
				if text, ok := unclassified[p.Item.ID]; ok {
					delete(unclassified, p.Item.ID)
					switch p.Item.Phase {
					case "final_answer":
						emit(ctx, events, driver.Event{Kind: driver.Text, Text: text})
					case "commentary":
						emit(ctx, events, driver.Event{Kind: driver.Reasoning, Text: text})
					}
				}
				if tools[p.Item.ID] {
					delete(tools, p.Item.ID)
					emit(ctx, events, driver.Event{Kind: driver.Tool, Phase: driver.ToolEnd})
				}
				if p.Item.Type == "agentMessage" {
					last = p.Item.Text
					if p.Item.Phase == "final_answer" {
						final = p.Item.Text
					}
				}
			case "turn/completed":
				if p.Turn.ID != response.Turn.ID {
					continue
				}
				if s.permissionDenied.Load() {
					return out, protocol.Fail("PERMISSION_DENIED", "runtime requested unattended approval")
				}
				out.Cancelled = p.Turn.Status == "interrupted"
				if p.Turn.Status == "failed" {
					return out, protocol.Fail("RUNTIME_CRASHED", codexTurnError(p.Turn.Error))
				}

				out.Text = final
				if out.Text == "" {
					out.Text = last
				}
				return out, nil
			}
		}
	}
}

func codexTurnError(raw json.RawMessage) string {
	var failure struct {
		Message           string `json:"message"`
		AdditionalDetails string `json:"additionalDetails"`
	}
	if json.Unmarshal(raw, &failure) != nil || failure.Message == "" {
		return string(raw)
	}
	if failure.AdditionalDetails != "" {
		return failure.Message + "\n" + failure.AdditionalDetails
	}
	return failure.Message
}

func codexRequestRejection(method string) (any, *rpc.Error) {
	switch method {
	case "item/commandExecution/requestApproval", "item/fileChange/requestApproval":
		return map[string]string{"decision": "cancel"}, nil
	case "item/permissions/requestApproval":
		return map[string]any{"permissions": map[string]any{}, "scope": "turn"}, nil
	case "item/tool/requestUserInput":
		return map[string]any{"answers": map[string]any{}}, nil
	case "mcpServer/elicitation/request":
		return map[string]string{"action": "decline"}, nil
	default:
		return nil, &rpc.Error{Code: -32601, Message: "Unattended client request is unsupported"}
	}
}

// stopTurn interrupts the turn and waits for Codex to end it. The app server also runs the Agent's
// other threads, so an unconfirmed stop leaves it running and is reported to the engine.
func (s *codexSession) stopTurn(notifications <-chan rpc.Message, turnID string, items map[string]bool) error {
	ctx, cancel := context.WithTimeout(context.Background(), stopConfirmWait)
	defer cancel()
	if err := s.Cancel(ctx); err != nil {
		return driver.ErrStopUnconfirmed
	}
	for {
		select {
		case <-ctx.Done():
			return driver.ErrStopUnconfirmed
		case <-s.client.Done():
			return nil
		case event := <-notifications:
			var p struct {
				Turn struct {
					ID string `json:"id"`
				} `json:"turn"`
			}
			if event.Method == "turn/completed" && json.Unmarshal(event.Params, &p) == nil && p.Turn.ID == turnID {
				s.terminate(ctx, items)
				return nil
			}
		}
	}
}

// terminate ends the commands a stopped turn started: an interrupted Codex turn leaves them
// running as background terminals. Terminals of other turns are left alone. Codex versions
// without these methods answer with an error, which leaves nothing more to do.
func (s *codexSession) terminate(ctx context.Context, items map[string]bool) {
	if len(items) == 0 {
		return
	}
	var list struct {
		Data []struct {
			ItemID    string `json:"itemId"`
			ProcessID string `json:"processId"`
		} `json:"data"`
	}
	if s.client.Call(ctx, "thread/backgroundTerminals/list", map[string]string{"threadId": s.id}, &list) != nil {
		return
	}
	for _, t := range list.Data {
		if items[t.ItemID] {
			_ = s.client.Call(ctx, "thread/backgroundTerminals/terminate", map[string]string{"threadId": s.id, "processId": t.ProcessID}, nil)
		}
	}
}
func (s *codexSession) Cancel(ctx context.Context) error {
	s.mu.Lock()
	turn := s.turn
	s.mu.Unlock()
	if turn == "" {
		return nil
	}
	return s.client.Call(ctx, "turn/interrupt", map[string]string{"threadId": s.id, "turnId": turn}, nil)
}

// Configure applies a changed Agent configuration. The running app server belongs to the old
// configuration; it is marked stale and the next Start with no turn running replaces it.
func (c *Codex) Configure(agent config.Agent) {
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.Agent == agent {
		return
	}
	c.Agent = agent
	c.stale = c.client != nil
}

// Messages, reasoning and the echoed user input are not tool runs.
func toolItem(kind string) bool {
	return kind != "agentMessage" && kind != "reasoning" && kind != "userMessage"
}
