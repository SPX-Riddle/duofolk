// Package native drives the runtimes that the connector supports.
package native

import (
	"context"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"strings"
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

// ACP drives a runtime that speaks the Agent Client Protocol.
type ACP struct {
	Options
	mu                   sync.Mutex
	client               acpRPC
	info                 driver.Info
	load, resume, images bool
	sessions             sync.Map
	// live holds the session of each platform context key whose runtime process is still up,
	// so a later turn of the same context resumes nothing; see driver.Driver.
	live        map[string]*acpSession
	processMode string
	cleanup     func()
	// stale is set when Configure changed the Agent while the process was up. The process is
	// replaced at the next Start that finds no turn in Run, so a running turn is not cut off.
	stale   bool
	running atomic.Int32
	detail  string
	// starting and opening are the start and the session opens in progress. They run outside mu,
	// so a slow runtime never holds up the Agent's other conversations; see flight.
	starting *flight[driver.Info]
	opening  map[string]*flight[*acpSession]
	// generation changes with every Stop, so a start that finishes after it is thrown away.
	generation int
}
type acpRPC interface {
	Call(context.Context, string, any, any) error
	Notify(string, any) error
	Handle(string, func(rpc.Message))
	Done() <-chan struct{}
	Close() error
}
type acpSession struct {
	generation           store.Generation
	workdir              string
	canResume            bool
	recoverCancel        context.CancelFunc
	logRecovery          func(string, string)
	runtimeKey           string
	images               bool
	profile              acpProfile
	owner                *ACP
	client               acpRPC
	id, key, mode, model string
	// started is true once the native session holds a turn: it was restored or has received one.
	started  bool
	mu       sync.Mutex
	denials  int
	rejected chan struct{}
	// cancelRequested tells a stop confirmation from a runtime that ends a turn as cancelled on its
	// own: OpenClaw does so when the model answers with its silent-reply marker NO_REPLY.
	cancelRequested atomic.Bool
	// While the runtime runs a turn of its own, the prompt waits between retries (waiting); Cancel
	// sets halted and cancels the wait. Guarded by mu and reset by each run.
	waiting, halted bool
}

// busyRetryWait is how long a prompt rejected with the profile's BusyCode waits before it is sent again.
var busyRetryWait = 2 * time.Second

// Start starts the runtime process, negotiates capabilities and returns its version. Concurrent
// turns share one start, and each stops waiting for it at its own deadline.
func (a *ACP) Start(ctx context.Context) (driver.Info, error) {
	lifecycle := -1
	for {
		a.mu.Lock()
		if err := lifecycleOf(&lifecycle, a.generation); err != nil {
			a.mu.Unlock()
			return driver.Info{}, err
		}
		if a.client != nil {
			select {
			case <-a.client.Done():
			default:
				// Until the turns of the old configuration finish, new turns join that process.
				if !a.stale || a.running.Load() > 0 {
					info := a.info
					a.mu.Unlock()
					return info, nil
				}
			}
		}
		call := a.starting
		if call == nil {
			call = newFlight[driver.Info]()
			a.starting = call
			old, cleanup := a.client, a.cleanup
			a.client, a.cleanup, a.live = nil, nil, nil
			a.stale = false
			a.detail = ""
			opts, mode, generation := a.Options, a.processMode, a.generation
			launch, done := detach(ctx)
			go func() {
				defer done()
				if old != nil {
					_ = old.Close()
				}
				if cleanup != nil {
					cleanup()
				}
				a.settleStart(launch, call, generation, opts.Agent)(a.launch(launch, opts, mode))
			}()
		}
		a.mu.Unlock()
		info, retry, err := call.wait(ctx)
		if !retry {
			return info, err
		}
	}
}

// acpStarted is a runtime process that finished initialize.
type acpStarted struct {
	client               acpRPC
	cleanup              func()
	info                 driver.Info
	load, resume, images bool
}

func (a *ACP) launch(ctx context.Context, o Options, mode string) (acpStarted, error) {
	profile, ok := lookupProfile(o.Agent.Runtime)
	if !ok {
		return acpStarted{}, protocol.Fail("UNSUPPORTED_RUNTIME", "runtime has no ACP profile")
	}
	v, err := probeVersion(ctx, o.Agent.Runtime, o.Agent.Executable)
	if err != nil {
		return acpStarted{}, err
	}
	args := append([]string{}, profile.Args...)
	env := append([]string{}, o.Environment...)
	if profile.Hooks.Environment != nil {
		if env, err = profile.Hooks.Environment(env); err != nil {
			return acpStarted{}, err
		}
	}
	var cleanup func()
	if mode != "" {
		steps := profile.Modes[mode]
		args = append(args, steps.ProcessArgs...)
		env = append(env, steps.ProcessEnv...)
		if profile.Hooks.Launch != nil {
			var extra []string
			extra, cleanup, err = profile.Hooks.Launch(mode, o.Agent.Workdir)
			if err != nil {
				return acpStarted{}, err
			}
			args = append(args, extra...)
		}
	}
	fail := func(err error) (acpStarted, error) {
		if cleanup != nil {
			cleanup()
		}
		return acpStarted{}, err
	}
	// The runtime process outlives Start (the caller's ctx is only the startup probe), and the ctx given to
	// process.Start would kill it when it ends; Stop closes the process instead.
	p, err := o.start(context.Background(), args, env)
	if err != nil {
		return fail(err)
	}
	client := rpc.New(p, true)
	client.SetRequests(func(request rpc.Message) { a.request(client, profile, request) })
	var response struct {
		ProtocolVersion   int `json:"protocolVersion"`
		AgentCapabilities struct {
			LoadSession        bool `json:"loadSession"`
			PromptCapabilities struct {
				Image bool `json:"image"`
			} `json:"promptCapabilities"`
			SessionCapabilities struct {
				Resume json.RawMessage `json:"resume"`
			} `json:"sessionCapabilities"`
		} `json:"agentCapabilities"`
		AuthMethods []struct {
			ID string `json:"id"`
		} `json:"authMethods"`
	}
	err = acpCall(
		ctx,
		client,
		"initialize",
		map[string]any{
			"protocolVersion":    1,
			"clientInfo":         map[string]string{"name": "duofolk", "version": buildinfo.Version},
			"clientCapabilities": map[string]any{"fs": map[string]bool{"readTextFile": false, "writeTextFile": false}, "terminal": false},
		},
		&response,
	)
	offered := false
	for _, method := range response.AuthMethods {
		offered = offered || profile.Auth != "" && method.ID == profile.Auth
	}
	if err == nil && offered {
		err = authenticate(ctx, client, profile.Auth)
	}
	if err != nil {
		_ = client.Close()
		return fail(err)
	}
	resume := response.AgentCapabilities.SessionCapabilities.Resume
	return acpStarted{
		client:  client,
		cleanup: cleanup,
		info:    driver.Info{Version: v, LoggedIn: true},
		load:    response.AgentCapabilities.LoadSession,
		resume:  len(resume) > 0 && string(resume) != "null",
		images:  response.AgentCapabilities.PromptCapabilities.Image,
	}, nil
}

// settleStart records the outcome of a start and wakes the turns waiting for it.
func (a *ACP) settleStart(ctx context.Context, call *flight[driver.Info], generation int, agent config.Agent) func(acpStarted, error) {
	return func(started acpStarted, err error) {
		a.mu.Lock()
		// Stop drops the start in progress; a later Start may already run its own.
		if a.starting == call {
			a.starting = nil
		}
		// A start that a Stop overtook reports the Stop, whatever else ended it.
		if a.generation != generation {
			started.info, err = driver.Info{}, errStopped
		} else if err == nil {
			a.client, a.cleanup, a.info = started.client, started.cleanup, started.info
			a.load, a.resume, a.images = started.load, started.resume, started.images
			// Configure ran during the start; the next Start without a running turn relaunches.
			a.stale = a.Agent != agent
			started.client = nil
		}
		a.mu.Unlock()
		if started.client != nil {
			_ = started.client.Close()
			if started.cleanup != nil {
				started.cleanup()
			}
		}
		call.finish(ctx, started.info, err)
	}
}

// acpAuthRequired is the ACP error code for a request that needs a login.
const acpAuthRequired = -32000

// acpCall maps authRequired, which any request may return, to the platform's login failure.
func acpCall(ctx context.Context, client acpRPC, method string, params, response any) error {
	err := client.Call(ctx, method, params, response)
	var rejected *rpc.Error
	if errors.As(err, &rejected) && rejected.Code == acpAuthRequired {
		return protocol.Fail("RUNTIME_NOT_LOGGED_IN", "log in with the runtime CLI first: "+rejected.Message)
	}
	return err
}

func notLoggedIn(err error) bool {
	var failure *protocol.Error
	return errors.As(err, &failure) && failure.Name == "RUNTIME_NOT_LOGGED_IN"
}

func authenticate(ctx context.Context, client acpRPC, method string) error {
	err := acpCall(ctx, client, "authenticate", map[string]string{"methodId": method}, nil)
	if RuntimeRejected(err) {
		return protocol.Fail("RUNTIME_NOT_LOGGED_IN", "log in with the runtime CLI first")
	}
	return err
}

// acpResponder answers the requests a runtime sends to the connector.
type acpResponder interface {
	Respond(rpc.Message, any, *rpc.Error) error
	Notify(string, any) error
}

func (a *ACP) request(client acpResponder, profile acpProfile, request rpc.Message) {
	if request.Method == "session/request_permission" {
		a.permission(client, request)
		return
	}
	if reply, ok := profile.Requests[request.Method]; ok {
		var p struct {
			SessionID string `json:"sessionId"`
		}
		lenient(request.Params, &p)
		mode := ""
		if v, ok := a.sessions.Load(p.SessionID); ok {
			mode = v.(*acpSession).mode
		}
		_ = client.Respond(request, reply.result(mode), nil)
		return
	}
	if strings.HasPrefix(request.Method, "fs/") || strings.HasPrefix(request.Method, "terminal/") {
		_ = client.Respond(request, nil, &rpc.Error{Code: -32601, Message: "Client filesystem and terminal are unsupported"})
		return
	}
	// An unanswered extension request can block a turn; the log line shows which one needs a profile entry.
	if a.Stderr != nil {
		_, _ = fmt.Fprintf(a.Stderr, "duofolk: unsupported runtime request %q\n", request.Method)
	}
	_ = client.Respond(request, nil, &rpc.Error{Code: -32601, Message: "Method not found"})
}

func (a *ACP) permission(client acpResponder, request rpc.Message) {
	var p struct {
		SessionID string `json:"sessionId"`
		Options   []struct {
			OptionID string `json:"optionId"`
			Kind     string `json:"kind"`
		} `json:"options"`
	}
	lenient(request.Params, &p)
	v, ok := a.sessions.Load(p.SessionID)
	kind := "reject_once"
	if ok && v.(*acpSession).mode == "full" {
		kind = "allow_once"
	}
	selected := ""
	for _, option := range p.Options {
		if option.Kind == kind {
			selected = option.OptionID
			break
		}
	}
	response := map[string]any{"outcome": map[string]string{"outcome": "cancelled"}}
	if selected != "" {
		response["outcome"] = map[string]string{"outcome": "selected", "optionId": selected}
	}
	_ = client.Respond(request, response, nil)
	if ok && kind == "reject_once" {
		s := v.(*acpSession)
		s.mu.Lock()
		s.denials++
		denied := s.denials >= 3
		s.mu.Unlock()
		if denied {
			select {
			case s.rejected <- struct{}{}:
			default:
			}
			_ = client.Notify("session/cancel", map[string]string{"sessionId": p.SessionID})
		}
	}
}

// OpenSession returns the session for key: the live one when it still matches, else a new or resumed one.
// Sessions of different keys open at the same time; a second open of the same key waits for the first.
func (a *ACP) OpenSession(ctx context.Context, key, mode string) (driver.Session, error) {
	lifecycle := -1
	for {
		a.mu.Lock()
		if err := lifecycleOf(&lifecycle, a.generation); err != nil {
			a.mu.Unlock()
			return nil, err
		}
		client := a.client
		if client == nil {
			a.mu.Unlock()
			return nil, fmt.Errorf("ACP runtime is not started")
		}
		if s := a.live[key]; s != nil && s.client == client && s.mode == mode {
			a.mu.Unlock()
			return s, nil
		}
		call := a.opening[key]
		if call == nil {
			call = newFlight[*acpSession]()
			if a.opening == nil {
				a.opening = map[string]*flight[*acpSession]{}
			}
			a.opening[key] = call
			started := acpStarted{client: client, load: a.load, resume: a.resume, images: a.images}
			opts, lifecycle := a.Options, a.generation
			// Generation takes only the mapping's generation lock, never one held during a write.
			generation := opts.Sessions.Generation(key)
			open, done := detach(ctx)
			go func() {
				defer done()
				s, warning, err := a.openSession(open, opts, started, key, mode, generation, nil)
				a.settleOpen(open, key, call, lifecycle, s, warning, err)
			}()
		}
		a.mu.Unlock()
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

// settleOpen records an opened session as live and wakes the turns waiting for it.
func (a *ACP) settleOpen(ctx context.Context, key string, call *flight[*acpSession], lifecycle int, s *acpSession, warning string, err error) {
	a.mu.Lock()
	// Stop and Discard remove the open, so an open that is no longer current changes nothing.
	current := a.opening[key] == call
	if current {
		delete(a.opening, key)
	}
	// A stopped lifecycle wins over any other end: its waiters must not open again in the next one.
	switch {
	case a.generation != lifecycle:
		err = errStopped
	case err != nil:
	case !current:
		err = errDiscarded
	}
	if err == nil && s.client == a.client {
		a.sessions.Store(s.id, s)
		if a.live == nil {
			a.live = map[string]*acpSession{}
		}
		a.live[key] = s
		a.detail = warning
	}
	if notLoggedIn(err) {
		// The process started before the login; the next Start checks again with a new one.
		a.stale = true
	}
	a.mu.Unlock()
	call.finish(ctx, s, err)
}

// openSession restores or creates the native session of key. It runs outside a.mu.
func (a *ACP) openSession(ctx context.Context, o Options, started acpStarted, key, mode string, generation store.Generation, replace *store.Mapping) (*acpSession, string, error) {
	profile, _ := lookupProfile(o.Agent.Runtime)
	steps, ok := profile.Modes[mode]
	if !ok {
		return nil, "", unsupportedMode()
	}
	client := started.client
	mapping, exists := o.Sessions.Get(key)
	if replace != nil {
		if !exists || mapping != *replace {
			return nil, "", errDiscarded
		}
		mapping, exists = store.Mapping{}, false
	}
	restored := exists && profile.Hooks.RestoreByKey
	prep := acpSessionPrep{RuntimeKey: mapping.RuntimeKey}
	if profile.Hooks.BeforeSession != nil {
		var err error
		if prep, err = profile.Hooks.BeforeSession(ctx, o, mapping, exists, mode); err != nil {
			return nil, "", err
		}
	}
	runtimeKey := prep.RuntimeKey
	params := map[string]any{"cwd": o.Agent.Workdir, "mcpServers": []any{}}
	if runtimeKey != "" {
		params["_meta"] = map[string]string{"sessionKey": runtimeKey}
	}
	var raw json.RawMessage
	var err error
	if exists {
		params["sessionId"] = mapping.ID
		err = restoreACP(ctx, o, started, profile, params, &raw)
		// A runtime that answered with an error cannot restore this session; start a new one.
		if err != nil && !RuntimeRejected(err) {
			return nil, "", err
		}
	}
	if !exists || err != nil {
		delete(params, "sessionId")
		err = acpCall(ctx, client, "session/new", params, &raw)
		exists = false
	}
	if err != nil {
		return nil, "", err
	}
	// Only the session ID is required; a field in an unexpected shape must not fail the session.
	var response acpSessionResponse
	lenient(raw, &response)
	if exists {
		response.SessionID = mapping.ID
	}
	if response.SessionID == "" {
		return nil, "", fmt.Errorf("ACP runtime returned no session ID")
	}
	warnings, err := applyMode(ctx, client, response, steps, mode)
	if err != nil {
		return nil, "", err
	}
	if prep.Warning != "" {
		warnings = append([]string{prep.Warning}, warnings...)
	}
	model := response.model()
	if model == "" {
		model = prep.Model
	}
	s := &acpSession{
		generation:  generation,
		workdir:     o.Agent.Workdir,
		canResume:   started.resume,
		logRecovery: o.sessionOptions().recovery,
		runtimeKey:  runtimeKey,
		owner:       a,
		client:      client,
		id:          response.SessionID,
		key:         key,
		mode:        mode,
		model:       model,
		images:      started.images && profile.Images == imagesNative,
		profile:     profile,
		started:     exists || restored,
		rejected:    make(chan struct{}, 1),
	}
	var stored bool
	next := store.Mapping{RuntimeKey: s.runtimeKey, ID: s.id}
	if replace != nil {
		if next.ID == replace.ID {
			return nil, "", errors.New("runtime returned the occupied session")
		}
		stored, err = o.Sessions.ReplaceIf(key, *replace, next, generation)
	} else {
		stored, err = o.Sessions.PutIf(key, next, generation)
	}
	if err != nil {
		return nil, "", err
	}
	if !stored {
		return nil, "", errDiscarded
	}
	return s, strings.Join(warnings, "; "), nil
}

type acpSessionResponse struct {
	SessionID string `json:"sessionId"`
	Modes     struct {
		AvailableModes []struct {
			ID string `json:"id"`
		} `json:"availableModes"`
	} `json:"modes"`
	Models struct {
		CurrentModelID string `json:"currentModelId"`
	} `json:"models"`
	ConfigOptions []struct {
		ID           string `json:"id"`
		CurrentValue string `json:"currentValue"`
		// A select lists values directly or in groups that hold their own options.
		Options []struct {
			Value   string `json:"value"`
			Options []struct {
				Value string `json:"value"`
			} `json:"options"`
		} `json:"options"`
	} `json:"configOptions"`
}

func (r acpSessionResponse) model() string {
	for _, option := range r.ConfigOptions {
		if option.ID == "model" {
			return option.CurrentValue
		}
	}
	return r.Models.CurrentModelID
}

func (r acpSessionResponse) offersOption(id, value string) bool {
	for _, option := range r.ConfigOptions {
		if option.ID != id {
			continue
		}
		for _, choice := range option.Options {
			if choice.Value == value {
				return true
			}
			for _, grouped := range choice.Options {
				if grouped.Value == value {
					return true
				}
			}
		}
	}
	return false
}

func (r acpSessionResponse) offersMode(id string) bool {
	for _, mode := range r.Modes.AvailableModes {
		if mode.ID == id {
			return true
		}
	}
	return false
}

// applyMode runs the steps of a run mode. A missing mode ID or value fails instead of falling back
// to the runtime's default, so a renamed mode cannot silently widen permissions.
func applyMode(ctx context.Context, client acpRPC, response acpSessionResponse, steps acpMode, mode string) ([]string, error) {
	var warnings []string
	for _, option := range steps.ConfigOptions {
		if !response.offersOption(option.ID, option.Value) {
			if mode == "full" {
				warnings = append(warnings, "full mode skipped unsupported setting "+option.ID+"="+option.Value)
				continue
			}
			return nil, protocol.Fail("UNSUPPORTED_RUNTIME", "the runtime does not offer the session setting "+option.ID+"="+option.Value)
		}
		params := map[string]string{"sessionId": response.SessionID, "configId": option.ID, "value": option.Value}
		if err := acpCall(ctx, client, "session/set_config_option", params, nil); err != nil {
			return nil, err
		}
	}
	if steps.SessionMode == "" {
		return warnings, nil
	}
	if !response.offersMode(steps.SessionMode) {
		if mode == "full" {
			warnings = append(warnings, "full mode skipped unsupported mode "+steps.SessionMode)
			return warnings, nil
		}
		return nil, protocol.Fail("UNSUPPORTED_RUNTIME", "the runtime does not offer the session mode "+steps.SessionMode)
	}
	return warnings, acpCall(ctx, client, "session/set_mode", map[string]string{"sessionId": response.SessionID, "modeId": steps.SessionMode}, nil)
}

// RuntimeDetail returns the latest non-fatal degradation recorded while opening a session.
func (a *ACP) RuntimeDetail() string {
	a.mu.Lock()
	defer a.mu.Unlock()
	return a.detail
}

// Stop closes the runtime process. A start or an open still in progress is thrown away when it
// finishes, and a turn waiting for it gets no session; the next Start begins a new lifecycle. The
// mappings stored so far stay, so that lifecycle resumes the sessions.
func (a *ACP) Stop(context.Context) error {
	a.mu.Lock()
	a.generation++
	client, cleanup := a.client, a.cleanup
	a.client, a.cleanup, a.live = nil, nil, nil
	a.starting, a.opening = nil, nil
	a.stale = false
	a.mu.Unlock()
	if a.Sessions != nil {
		a.Sessions.Invalidate()
	}
	if client == nil {
		return nil
	}
	err := client.Close()
	if cleanup != nil {
		cleanup()
	}
	return err
}

// Run runs one turn. While it runs, Start keeps the process even if Configure marked it stale.
// A turn that fails, other than by cancellation, drops the session from live, so the next
// turn restores or recreates it instead of reusing a session the runtime may have broken.
func (s *acpSession) Run(ctx context.Context, input driver.Input, events chan<- driver.Event) (driver.Outcome, error) {
	s.owner.running.Add(1)
	defer s.owner.running.Add(-1)
	out, err := s.run(ctx, input, events)
	if errors.Is(err, errWriterBusy) && ctx.Err() == nil && !s.cancelRequested.Load() {
		out, err = s.runFresh(ctx, input, events)
	}
	if err != nil && ctx.Err() == nil {
		s.owner.forget(s, notLoggedIn(err))
	}
	return out, err
}

// forget drops a failed session from live; relaunch also replaces the process at the next Start.
func (a *ACP) forget(s *acpSession, relaunch bool) {
	a.mu.Lock()
	defer a.mu.Unlock()
	if a.live[s.key] == s {
		delete(a.live, s.key)
	}
	if relaunch && a.client == s.client {
		a.stale = true
	}
}

// Discard drops the session of key. The process keeps running the Agent's other sessions.
func (a *ACP) Discard(key string) error {
	a.drop(key)
	return a.Sessions.Delete(key)
}

// drop forgets key's live session and its open in progress, without waiting for that open: its
// late session is thrown away, see settleOpen and Sessions.PutIf.
func (a *ACP) drop(key string) {
	a.mu.Lock()
	delete(a.live, key)
	delete(a.opening, key)
	a.mu.Unlock()
}
func (s *acpSession) run(ctx context.Context, input driver.Input, events chan<- driver.Event) (driver.Outcome, error) {
	s.mu.Lock()
	s.denials = 0
	s.waiting, s.halted = false, false
	s.mu.Unlock()
	s.cancelRequested.Store(false)
	select {
	case <-s.rejected:
	default:
	}
	eventCtx, stopEvents := context.WithCancel(ctx)
	defer stopEvents()
	overflow := make(chan struct{}, 1)
	var mu sync.Mutex
	tools := map[string]bool{}
	out := driver.Outcome{Model: s.model}
	// The reply is the last assistant message; earlier ones and text before a tool call move to
	// the reasoning, see draft.
	var reply draft
	var activity atomic.Bool
	messageID := ""
	s.client.Handle(s.id, func(message rpc.Message) {
		if message.Method != "session/update" {
			return
		}
		var p struct {
			SessionID string `json:"sessionId"`
			Update    struct {
				SessionUpdate string `json:"sessionUpdate"`
				// Message chunks carry one content block; tool updates carry a list.
				RawContent json.RawMessage             `json:"content"`
				Content    struct{ Type, Text string } `json:"-"`
				MessageID  string                      `json:"messageId"`
				ToolCallID string                      `json:"toolCallId"`
				Status     string                      `json:"status"`
			} `json:"update"`
		}
		if json.Unmarshal(message.Params, &p) != nil || p.SessionID != s.id {
			return
		}
		// Between retries the updates are the runtime's own turn, which is not this one.
		s.mu.Lock()
		waiting := s.waiting
		s.mu.Unlock()
		if waiting {
			return
		}
		switch p.Update.SessionUpdate {
		case "agent_message_chunk", "agent_thought_chunk", "tool_call", "tool_call_update":
			activity.Store(true)
		}
		lenient(p.Update.RawContent, &p.Update.Content)
		mu.Lock()
		defer mu.Unlock()
		switch p.Update.SessionUpdate {
		case "agent_message_chunk":
			// A chunk without a messageId is the runtime's own notice, not the model's reply.
			if p.Update.Content.Type != "text" || s.profile.TextNeedsMessageID && p.Update.MessageID == "" {
				emit(eventCtx, events, driver.Event{Kind: driver.Working})
				break
			}
			if p.Update.MessageID != "" && messageID != "" && p.Update.MessageID != messageID {
				_ = reply.retire(eventCtx, events)
				out.Text = ""
			}
			if p.Update.MessageID != "" {
				messageID = p.Update.MessageID
			}
			if len(p.Update.Content.Text) > protocol.MaxFileBytes-len(out.Text) {
				select {
				case overflow <- struct{}{}:
				default:
				}
				break
			}
			out.Text += p.Update.Content.Text
			reply.add(eventCtx, events, p.Update.Content.Text)
		case "agent_thought_chunk":
			emit(eventCtx, events, driver.Event{Kind: driver.Reasoning, Text: p.Update.Content.Text})
		case "tool_call":
			_ = reply.retire(eventCtx, events)
			out.Text = ""
			if !finishedTool(p.Update.Status) && !tools[p.Update.ToolCallID] {
				tools[p.Update.ToolCallID] = true
				emit(eventCtx, events, driver.Event{Kind: driver.Tool, Phase: driver.ToolStart})
			} else {
				emit(eventCtx, events, driver.Event{Kind: driver.Tool})
			}
		case "tool_call_update":
			if finishedTool(p.Update.Status) && tools[p.Update.ToolCallID] {
				delete(tools, p.Update.ToolCallID)
				emit(eventCtx, events, driver.Event{Kind: driver.Tool, Phase: driver.ToolEnd})
			} else {
				emit(eventCtx, events, driver.Event{Kind: driver.Tool})
			}
		}
	})
	defer s.client.Handle(s.id, nil)
	content := []map[string]any{{"type": "text", "text": input.Text(!s.started)}}
	s.started = true
	if s.images {
		for _, path := range input.Images {
			b, mime, err := imageData(path)
			if err != nil {
				return out, err
			}
			content = append(content, map[string]any{"type": "image", "data": base64.StdEncoding.EncodeToString(b), "mimeType": mime})
		}
	}
	var response acpPromptResponse
	// Not derived from ctx: a cancelled turn first sends session/cancel and waits for the prompt to
	// finish (stop below), and only then cancels the call.
	callCtx, callCancel := context.WithCancel(context.Background())
	defer callCancel()
	completed := make(chan error, 1)
	// A rejected attempt may have overlapped the end of the runtime's own turn; what arrived
	// meanwhile is dropped and the tools it opened are closed, so the engine's idle timer runs.
	discard := func() {
		mu.Lock()
		defer mu.Unlock()
		out.Text = ""
		reply.drop(eventCtx, events)
		for id := range tools {
			delete(tools, id)
			emit(eventCtx, events, driver.Event{Kind: driver.Tool, Phase: driver.ToolEnd})
		}
	}
	go func() { completed <- s.prompt(callCtx, content, &response, discard, &activity) }()
	// The process also runs the Agent's other sessions, so an unconfirmed stop leaves it running;
	// the engine then discards this session.
	stop := func(cause error) (driver.Outcome, error) {
		stopEvents()
		_ = s.Cancel(context.Background())
		select {
		case err := <-completed:
			if s.failedStop(err) {
				cause = errors.Join(cause, driver.ErrStopUnconfirmed)
			}
		case <-time.After(stopConfirmWait):
			callCancel()
			_ = <-completed
			cause = errors.Join(cause, driver.ErrStopUnconfirmed)
		}
		mu.Lock()
		defer mu.Unlock()
		return out, cause
	}
	var err error
	select {
	case err = <-completed:
	case <-overflow:
		return stop(protocol.Fail("MESSAGE_TOO_LONG", "runtime output exceeds buffer limit"))
	case <-s.rejected:
		return stop(protocol.Fail("PERMISSION_DENIED", "runtime repeatedly requested denied permissions"))
	case <-ctx.Done():
		return stop(ctx.Err())
	}
	select {
	case <-overflow:
		return driver.Outcome{}, protocol.Fail("MESSAGE_TOO_LONG", "runtime output exceeds buffer limit")
	default:
	}
	if err != nil {
		mu.Lock()
		defer mu.Unlock()
		if advice := s.profile.Hooks.Advice; advice != nil && !errors.Is(err, context.Canceled) {
			err = advice(err)
		}
		if s.failedStop(err) {
			err = errors.Join(err, driver.ErrStopUnconfirmed)
		}
		return out, err
	}
	s.mu.Lock()
	denials := s.denials
	s.mu.Unlock()
	if denials >= 3 {
		mu.Lock()
		defer mu.Unlock()
		return out, protocol.Fail("PERMISSION_DENIED", "runtime repeatedly requested denied permissions")
	}
	mu.Lock()
	defer mu.Unlock()
	out.Cancelled = response.StopReason == "cancelled" && s.cancelRequested.Load()
	if response.StopReason != "end_turn" && response.StopReason != "cancelled" {
		return out, protocol.Fail("RUNTIME_CRASHED", "stopReason: "+response.StopReason)
	}
	return out, nil
}

type acpPromptResponse struct {
	StopReason string `json:"stopReason"`
}

// failedStop reports a prompt that session/cancel ended with an error instead of the cancelled
// stop reason. The runtime may have left its native session broken: Hermes then keeps the
// session busy for good and only queues later prompts. The stop counts as unconfirmed, so the
// engine gives the session up and the next turn starts a new one.
func (s *acpSession) failedStop(err error) bool {
	return err != nil && !errors.Is(err, context.Canceled) && s.cancelRequested.Load()
}

// prompt sends the turn. While the runtime runs a turn of its own it rejects the prompt with the
// profile's BusyCode, and the prompt is sent again every busyRetryWait until the runtime takes it
// or Cancel ends the wait, which ends the turn as cancelled. discard drops what a rejected attempt
// gathered.
func (s *acpSession) prompt(ctx context.Context, content []map[string]any, response *acpPromptResponse, discard func(), activity *atomic.Bool) error {
	params := map[string]any{"sessionId": s.id, "prompt": content}
	var waits int
	var reopened bool
	for {
		err := acpCall(ctx, s.client, "session/prompt", params, response)
		reopen := false
		if !s.profile.busy(err) {
			// Kimi rejects these requests before launching a turn. Never replay a
			// transport error, a completed prompt or a request that emitted output.
			if s.profile.ID != "kimi" || activity.Load() {
				return err
			}
			switch kimiRejection(err) {
			case "session.occupied":
				if waits >= maxWriterWaits {
					return errors.Join(errWriterBusy, err)
				}
				waits++
			case "session.stale":
				if reopened {
					return errors.Join(errWriterBusy, err)
				}
				reopen, reopened = true, true
			default:
				return err
			}
		}
		s.mu.Lock()
		waitCtx, cancel := context.WithCancel(ctx)
		s.waiting, s.recoverCancel = true, cancel
		halted := s.halted
		s.mu.Unlock()
		discard()
		if !halted {
			if reopen {
				err = s.reopenKimi(waitCtx)
				if err != nil {
					// A stopped re-open can leave the handle closed or without the
					// requested permission mode. Never hand it to another turn.
					s.owner.forget(s, notLoggedIn(err))
				}
			} else {
				if waits == 1 && s.logRecovery != nil {
					s.logRecovery("writer occupied", "wait for release")
				}
				err = waitWriter(waitCtx)
			}
		}
		cancel()
		s.mu.Lock()
		s.waiting, s.recoverCancel, halted = false, nil, s.halted
		s.mu.Unlock()
		if halted {
			response.StopReason = "cancelled"
			return nil
		}
		if err != nil {
			return err
		}
		if ctx.Err() != nil {
			return ctx.Err()
		}
	}
}

func (s *acpSession) Cancel(context.Context) error {
	s.cancelRequested.Store(true)
	s.mu.Lock()
	waiting := s.waiting
	if s.recoverCancel != nil {
		s.recoverCancel()
	}
	s.halted = true
	s.mu.Unlock()
	// A waiting prompt is not with the runtime; the running turn is the runtime's own.
	if waiting {
		return nil
	}
	return s.client.Notify("session/cancel", map[string]string{"sessionId": s.id})
}

// Configure applies a changed Agent configuration. The running process belongs to the old
// configuration; it is marked stale and the next Start with no turn running replaces it.
func (a *ACP) Configure(agent config.Agent) {
	a.mu.Lock()
	defer a.mu.Unlock()
	if a.Agent == agent {
		return
	}
	a.Agent = agent
	a.stale = a.client != nil
}

func finishedTool(status string) bool { return status == "completed" || status == "failed" }
