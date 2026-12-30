// Package engine runs the turns of one Agent and reports their results.
package engine

import (
	"context"
	"errors"
	"fmt"
	"log/slog"
	"sort"
	"strings"
	"sync"
	"time"
	"unicode/utf8"

	"github.com/SPX-Riddle/duofolk/connector/internal/attach"
	"github.com/SPX-Riddle/duofolk/connector/internal/config"
	"github.com/SPX-Riddle/duofolk/connector/internal/driver"
	"github.com/SPX-Riddle/duofolk/connector/internal/protocol"
	"github.com/SPX-Riddle/duofolk/connector/internal/result"
	"github.com/SPX-Riddle/duofolk/connector/internal/rpc"
)

// Transport sends frames on the current connection. The server queues turns,
// so the engine runs every turn it receives at once. Send fails only while the
// connection is down or backed up; results are retried and resent on reconnect,
// so the engine ignores the error for every other frame.
type Transport interface {
	Send(protocol.Frame) error
}

// Options configures an Engine; zero values select defaults.
type Options struct {
	Agent config.Agent
	// AttachmentTimeout limits downloading the attachments of a turn from the instance.
	AttachmentTimeout time.Duration
	// IdleTimeout ends a turn without activity for this long; the clock starts with its preparation.
	IdleTimeout time.Duration
	StopWait    time.Duration
	Now         func() time.Time
	Runtime     func(protocol.RuntimeStatus)
	// Logger records each turn's lifecycle without message text; nil discards it.
	Logger *slog.Logger
}

// Result retries back off while connected; a reconnect resends immediately.
var resultRetry = []time.Duration{5 * time.Second, 15 * time.Second, 30 * time.Second}

const tombstone = 10 * time.Minute
const batchInterval = 150 * time.Millisecond

type entry struct {
	turn      protocol.Turn
	cancel    context.CancelFunc
	cancelled bool
	running   bool
	result    *protocol.Frame
	retryAt   time.Time
	attempt   int
	settledAt time.Time
	startedAt time.Time
}

// Engine runs the turns of one Agent and reports their results.
type Engine struct {
	runtimeState  string
	mu            sync.Mutex
	ctx           context.Context
	cancel        context.CancelFunc
	driver        driver.Driver
	transport     Transport
	files         *attach.Transfer
	options       Options
	entries       map[string]*entry
	active        int
	ceiling       string
	wg            sync.WaitGroup
	lastActivity  time.Time
	model         string
	version       string
	runtimeDetail string
	limits        result.Limits
}

// New returns an Engine that runs turns with d and sends frames on t.
func New(parent context.Context, d driver.Driver, t Transport, files *attach.Transfer, o Options) *Engine {
	if o.AttachmentTimeout == 0 {
		o.AttachmentTimeout = 30 * time.Second
	}
	if o.IdleTimeout == 0 {
		o.IdleTimeout = 600 * time.Second
	}
	if o.StopWait == 0 {
		o.StopWait = 10 * time.Second
	}
	if o.Now == nil {
		o.Now = time.Now
	}
	if o.Logger == nil {
		o.Logger = slog.New(slog.DiscardHandler)
	}
	ctx, cancel := context.WithCancel(parent)
	e := &Engine{
		ctx:          ctx,
		cancel:       cancel,
		driver:       d,
		transport:    t,
		files:        files,
		options:      o,
		entries:      map[string]*entry{},
		ceiling:      "full",
		lastActivity: o.Now(),
		limits:       result.DefaultLimits,
	}
	e.wg.Add(1)
	go e.loop()
	return e
}

// Receive handles a frame from the server.
func (e *Engine) Receive(frame protocol.Frame) error {
	switch frame.Type {
	case "turn":
		turn, err := protocol.Decode[protocol.Turn](frame)
		if err != nil {
			return err
		}
		if err = turn.Validate(); err != nil {
			return err
		}
		e.accept(turn)
	case "resultAck":
		v, err := protocol.Decode[protocol.Locator](frame)
		if err != nil {
			return err
		}
		if err = v.Validate(); err != nil {
			return err
		}
		e.mu.Lock()
		if ent := e.entries[v.Key()]; ent != nil && ent.result != nil {
			ent.result = nil
			ent.settledAt = e.options.Now()
			e.log(ent, "turn result acknowledged")
		}
		e.mu.Unlock()
	case "cancelTurn":
		v, err := protocol.Decode[protocol.CancelTurn](frame)
		if err != nil {
			return err
		}
		if err = v.Validate(); err != nil {
			return err
		}
		e.Cancel(v.Locator)
	case "error":
		return nil
	default:
		return protocol.Fail("UNSUPPORTED_TYPE", "unsupported frame type")
	}
	return nil
}

// accept acknowledges before running so the server can tell a lost turn from a
// turn that may already have executed. A duplicate is acknowledged again.
func (e *Engine) accept(turn protocol.Turn) {
	e.mu.Lock()
	defer e.mu.Unlock()
	key := turn.Locator().Key()
	e.ack(turn.Locator())
	if ent := e.entries[key]; ent != nil {
		if ent.result != nil {
			_ = e.transport.Send(*ent.result)
		}
		return
	}
	ent := &entry{turn: turn, running: true, startedAt: e.options.Now()}
	e.entries[key] = ent
	e.log(ent, "turn received")
	ctx, cancel := context.WithCancel(e.ctx)
	ent.cancel = cancel
	e.active++
	e.wg.Add(1)
	go e.run(ctx, ent)
}
func (e *Engine) ack(l protocol.Locator) {
	// A lost ack is reconciled from hello.activeTurns on reconnect.
	_ = protocol.Send(e.transport, "ack", "", l)
}

// ActiveTurns lists acknowledged turns whose result the server has not
// acknowledged. hello and ping report it for reconciliation.
func (e *Engine) ActiveTurns() []protocol.Locator {
	e.mu.Lock()
	defer e.mu.Unlock()
	list := []protocol.Locator{}
	for _, ent := range e.entries {
		if ent.running || ent.result != nil {
			list = append(list, ent.turn.Locator())
		}
	}
	sort.Slice(list, func(i, j int) bool { return list[i].Key() < list[j].Key() })
	return list
}
func (e *Engine) loop() {
	defer e.wg.Done()
	ticker := time.NewTicker(time.Second)
	defer ticker.Stop()
	for {
		select {
		case <-e.ctx.Done():
			return
		case <-ticker.C:
		}
		e.retry()
	}
}
func (e *Engine) retry() {
	e.mu.Lock()
	defer e.mu.Unlock()
	now := e.options.Now()
	for key, ent := range e.entries {
		if ent.result != nil && !now.Before(ent.retryAt) {
			_ = e.transport.Send(*ent.result)
			ent.attempt++
			ent.retryAt = now.Add(resultRetry[min(ent.attempt, len(resultRetry)-1)])
		}
		if !ent.settledAt.IsZero() && now.Sub(ent.settledAt) > tombstone {
			delete(e.entries, key)
		}
	}
}
func (e *Engine) run(ctx context.Context, ent *entry) {
	defer e.wg.Done()
	defer func() {
		if recovered := recover(); recovered != nil {
			e.complete(
				ent,
				protocol.Result{Locator: ent.turn.Locator(), Outcome: "failed", Error: protocol.Fail("RUNTIME_CRASHED", "driver panicked")},
			)
		}
		e.mu.Lock()
		e.active--
		e.lastActivity = e.options.Now()
		e.mu.Unlock()
	}()
	e.mu.Lock()
	idleTimeout := e.options.IdleTimeout
	e.mu.Unlock()
	// Starting the runtime and opening the session emit no events, so they take from the idle time.
	deadline := time.Now().Add(idleTimeout)
	prep, endPrep := context.WithDeadline(ctx, deadline)
	defer endPrep()
	info, err := e.driver.Start(prep)
	err = prepared(prep, err)
	e.Runtime(info, err)
	if err != nil {
		e.failure(ent, err)
		return
	}
	e.mu.Lock()
	if info.Model != "" {
		e.model = info.Model
	}
	mode := strictest(e.ceiling)
	workdir := e.options.Agent.Workdir
	e.mu.Unlock()
	input := driver.Input{
		Message:            ent.turn.Prompt.Message,
		MessageWithHistory: ent.turn.Prompt.MessageWithHistory,
		Workdir:            workdir,
	}
	release := func() {}
	if e.files != nil && ent.turn.TurnType == "chat" {
		download, downloaded := context.WithTimeout(prep, e.options.AttachmentTimeout)
		input.Message, input.MessageWithHistory, input.Images, release, err = e.files.Prepare(download, ent.turn)
		downloaded()
		if err != nil {
			e.failure(ent, prepared(prep, err))
			return
		}
	}
	defer release()
	session, err := e.driver.OpenSession(prep, ent.turn.ContextKey, mode)
	if err = prepared(prep, err); err != nil {
		e.failure(ent, err)
		return
	}
	if detailer, ok := e.driver.(driver.Detailer); ok {
		// A degradation found while opening the session is reported once, when it changes.
		e.mu.Lock()
		detail := detailer.RuntimeDetail()
		changed := detail != e.runtimeDetail
		e.runtimeDetail = detail
		e.mu.Unlock()
		if changed {
			e.runtimeStatus("")
		}
	}
	endPrep()
	if ctx.Err() != nil {
		e.failure(ent, context.Canceled)
		return
	}
	// The run gets its own context, so a stop always releases a driver waiting to emit events.
	runCtx, endRun := context.WithCancel(ctx)
	defer endRun()
	events := make(chan driver.Event, 64)
	type completed struct {
		out driver.Outcome
		err error
	}
	done := make(chan completed, 1)
	go func() {
		defer func() {
			if recover() != nil {
				done <- completed{err: protocol.Fail("RUNTIME_CRASHED", "driver panicked")}
			}
		}()
		out, err := session.Run(runCtx, input, events)
		done <- completed{out, err}
	}()
	// stop asks the runtime to end this turn only. Other conversations of the Agent may share its
	// process, so an unconfirmed stop gives up this conversation's native session instead.
	stop := func() error {
		endRun()
		e.interrupt(session)
		select {
		case response := <-done:
			return response.err
		case <-time.After(e.options.StopWait):
			return driver.ErrStopUnconfirmed
		}
	}
	out := newStream(ent.turn)
	// The opened session counts as activity, like any later runtime event.
	idle := time.NewTimer(idleTimeout)
	defer idle.Stop()
	tools := 0
	flush := time.NewTicker(batchInterval)
	defer flush.Stop()
	for {
		select {
		case event := <-events:
			if event.Kind == driver.Tool {
				switch event.Phase {
				case driver.ToolStart:
					tools++
				case driver.ToolEnd:
					tools = max(tools-1, 0)
				}
			}
			if !idle.Stop() {
				select {
				case <-idle.C:
				default:
				}
			}
			// A running tool may be silent for a long time; only its end restarts the clock.
			if tools == 0 {
				idle.Reset(idleTimeout)
			}
			out.add(event)
		case <-flush.C:
			if ent.turn.TurnType == "chat" {
				e.sendAll(out.flush())
			} else {
				_ = out.flush()
			}
		case response := <-done:
			// Events the runtime emitted before it returned may still be buffered; they belong to
			// the stream and the thinking before the result is settled.
			for drained := false; !drained; {
				select {
				case event := <-events:
					out.add(event)
				default:
					drained = true
				}
			}
			if ent.turn.TurnType == "chat" {
				e.sendAll(out.flush())
			} else {
				_ = out.flush()
			}
			e.abandon(ent, response.err)
			if response.err != nil {
				e.failure(ent, response.err)
				return
			}
			if response.out.Cancelled || ctx.Err() != nil {
				e.failure(ent, context.Canceled)
				return
			}
			final := protocol.Result{Locator: ent.turn.Locator()}
			if ent.turn.TurnType == "event" {
				final.Reply, final.Outcome, err = eventReply(response.out.Text)
			} else {
				e.mu.Lock()
				limits := e.limits
				e.mu.Unlock()
				// Uploads share the turn's context, so a stop ends them too.
				assembly, assemblyCancel := context.WithTimeout(ctx, 30*time.Second)
				// A nil *attach.Transfer would still be a non-nil Uploader; pass a nil interface instead.
				var upload result.Uploader
				if e.files != nil {
					upload = e.files
				}
				final.Reply, final.Outcome, err = result.AssembleWithin(assembly, ent.turn, response.out.Text, upload, limits)
				assemblyCancel()
				// A silent reply keeps no thinking.
				if final.Outcome == "replied" {
					final.Thinking = out.thinking.Value()
				}
			}
			if ctx.Err() != nil {
				e.failure(ent, context.Canceled)
				return
			}
			if err != nil {
				e.failure(ent, err)
				return
			}
			if response.out.Model != "" {
				final.Runtime = &struct {
					Model string `json:"model"`
				}{response.out.Model}
				e.recordModel(response.out.Model)
			}
			e.complete(ent, final)
			return
		case <-idle.C:
			e.abandon(ent, stop())
			e.failure(ent, idleTimeoutFailure())
			return
		case <-ctx.Done():
			e.abandon(ent, stop())
			e.failure(ent, context.Canceled)
			return
		}
	}
}

// eventReply is the text-only reply of an event turn. File markers are not parsed: an event
// turn uploads nothing, and an empty or silent output is noReply.
func eventReply(text string) (*protocol.Reply, string, error) {
	text = strings.TrimSpace(text)
	if text == "" || result.NoReply(text) {
		return nil, "noReply", nil
	}
	if utf8.RuneCountInString(text) > protocol.MaxTextCodePoints {
		return nil, "", protocol.Fail("MESSAGE_TOO_LONG", "event reply exceeds the text limit")
	}
	return &protocol.Reply{Text: text}, "replied", nil
}

// abandon discards the native session of a turn whose stop the runtime did not confirm, so the
// next turn of the context starts a new one; the runtime and the Agent's other sessions go on.
func (e *Engine) abandon(ent *entry, err error) {
	if !errors.Is(err, driver.ErrStopUnconfirmed) {
		return
	}
	discarded := e.driver.Discard(ent.turn.ContextKey)
	e.mu.Lock()
	defer e.mu.Unlock()
	if discarded != nil {
		e.log(ent, "turn stop unconfirmed", "discardError", discarded.Error())
		return
	}
	e.log(ent, "turn stop unconfirmed", "nextTurn", "new native session")
}
func (e *Engine) interrupt(session driver.Session) {
	ctx, cancel := context.WithTimeout(context.Background(), e.options.StopWait)
	defer cancel()
	_ = session.Cancel(ctx)
}
func (e *Engine) sendAll(frames []protocol.Frame) {
	for _, frame := range frames {
		_ = e.transport.Send(frame)
	}
}

func idleTimeoutFailure() error {
	return protocol.Fail("IDLE_TIMEOUT", "runtime produced no activity before its idle deadline")
}

// prepared reports a preparation step that failed because the turn's idle time ran out as IDLE_TIMEOUT.
// The step's own request is abandoned with its context; there is no session to stop yet.
func prepared(prep context.Context, err error) error {
	if err != nil && errors.Is(prep.Err(), context.DeadlineExceeded) {
		return idleTimeoutFailure()
	}
	return err
}
func (e *Engine) failure(ent *entry, err error) {
	outcome := "failed"
	failure := protocol.Fail("RUNTIME_CRASHED", err.Error())
	var known *protocol.Error
	var rejected *rpc.Error
	if errors.As(err, &known) {
		failure = known
	} else if errors.As(err, &rejected) {
		// Forward the runtime's own text without the JSON-RPC envelope.
		failure = protocol.Fail("RUNTIME_CRASHED", rejected.Message)
	}
	if errors.Is(err, context.Canceled) {
		outcome = "cancelled"
		failure = nil
	}
	if failure != nil && errors.Is(err, driver.ErrOpenClawGateway) {
		advice := "\n\n" + result.Text(ent.turn.OwnerLanguage, result.NoteOpenClawGateway)
		text := []rune(failure.Message)
		if room := protocol.MaxTextCodePoints - utf8.RuneCountInString(advice); len(text) > room {
			text = text[:room]
		}
		failure = &protocol.Error{Code: failure.Code, Name: failure.Name, Message: string(text) + advice}
	}
	e.complete(ent, protocol.Result{Locator: ent.turn.Locator(), Outcome: outcome, Error: failure})
}
func (e *Engine) complete(ent *entry, value protocol.Result) {
	e.mu.Lock()
	defer e.mu.Unlock()
	if !ent.running {
		return
	}
	if ent.cancelled {
		value.Outcome = "cancelled"
		value.Reply = nil
		value.Error = nil
	}
	value.FinishedAt = protocol.UTC(e.options.Now())
	id := config.ID()
	frame, err := protocol.NewFrame("turnResult", id, value)
	if err == nil {
		err = result.CheckFrame(frame)
	}
	if err != nil {
		value.Reply = nil
		value.Outcome = "failed"
		value.Error = protocol.Fail("MESSAGE_TOO_LONG", "result exceeds frame limit")
		// Without the reply the result holds only capped strings, so it encodes.
		frame, _ = protocol.NewFrame("turnResult", id, value)
	}
	ent.running = false
	ent.result = &frame
	ent.attempt = 0
	ent.retryAt = e.options.Now().Add(resultRetry[0])
	args := []any{"outcome", value.Outcome, "seconds", int(e.options.Now().Sub(ent.startedAt).Seconds())}
	if value.Error != nil {
		args = append(args, "error", value.Error.Code)
	}
	e.log(ent, "turn finished", args...)
	ent.turn.Prompt.Message = ""
	ent.turn.Prompt.MessageWithHistory = ""
	ent.turn.Attachments = nil
	_ = e.transport.Send(frame)
}

// Cancel stops a running turn; its cancelled result confirms the stop. A
// finished turn resends its result and an unknown turn needs no answer.
func (e *Engine) Cancel(l protocol.Locator) {
	e.mu.Lock()
	defer e.mu.Unlock()
	ent := e.entries[l.Key()]
	switch {
	case ent == nil:
	case ent.result != nil:
		_ = e.transport.Send(*ent.result)
	case ent.running && !ent.cancelled:
		ent.cancelled = true
		e.log(ent, "turn stop requested")
		ent.cancel()
	}
}

// log records one step of a turn. The caller holds e.mu.
func (e *Engine) log(ent *entry, msg string, args ...any) {
	l := ent.turn.Locator()
	e.options.Logger.Info(msg, append([]any{
		"agentId", e.options.Agent.ID, "turnType", l.TurnType, "conversationId", l.ConversationID, "turnId", l.TurnID,
	}, args...)...)
}

// stream batches runtime events into turnEvent frames. Text is append-only until a reset
// replaces it. Text and process events (thinking and tool) keep separate sequence counters that
// start at 1 for each turn; a reset does not restart its counter.
type stream struct {
	turn     protocol.Turn
	thinking *result.Thinking
	preview  result.StreamFilter
	reply    int
	sent     string
	broken   bool
	pending  []piece
	seq      map[string]int
}
type piece struct {
	kind  string
	text  string
	reset bool
}

func newStream(turn protocol.Turn) *stream {
	return &stream{turn: turn, thinking: &result.Thinking{}, seq: map[string]int{}}
}
func (s *stream) add(event driver.Event) {
	switch event.Kind {
	case driver.Reasoning:
		s.thinking.Add(event.Text)
		s.push("thinking", event.Text)
	case driver.Tool:
		if event.Phase != driver.ToolEnd {
			s.thinking.Add("[tool activity]\n")
			s.push("tool", "[tool activity]\n")
		}
	case driver.Text:
		// A rewritten draft replaces the public preview. The final result still
		// carries the runtime's complete reply.
		if s.broken {
			return
		}
		if event.Replace {
			// The reset is sent even without text: it is what clears the preview.
			s.preview = result.StreamFilter{}
			s.reply = len(event.Text)
			s.preview.Add(event.Text)
			s.sent = s.preview.Text()
			s.pending = append(s.pending, piece{kind: "text", text: s.sent, reset: true})
			return
		}
		if s.reply > protocol.MaxFileBytes {
			return
		}
		s.reply += len(event.Text)
		// The preview examines only the new text, never the reply accumulated so far.
		s.preview.Add(event.Text)
		safe := s.preview.Text()
		s.push("text", safe[len(s.sent):])
		s.sent = safe
	}
}
func (s *stream) push(kind, text string) {
	if text == "" {
		return
	}
	if n := len(s.pending); n > 0 && s.pending[n-1].kind == kind {
		s.pending[n-1].text += text
		return
	}
	s.pending = append(s.pending, piece{kind: kind, text: text})
}
func (s *stream) flush() []protocol.Frame {
	frames := []protocol.Frame{}
	for _, p := range s.pending {
		counter := "process"
		if p.kind == "text" {
			counter = "text"
		}
		for i, chunk := range chunks(p.text, protocol.MaxTextCodePoints) {
			s.seq[counter]++
			frame, err := protocol.NewFrame("turnEvent", "", protocol.TurnEvent{
				TurnType: s.turn.TurnType, ConversationID: s.turn.Conversation.ID, TurnID: s.turn.TurnID, Kind: p.kind,
				StreamSeq: fmt.Sprint(s.seq[counter]), Text: chunk,
				Reset: p.reset && i == 0,
			})
			if err != nil {
				// Like a rewritten draft: the preview stops and the final result still carries the reply.
				s.broken = true
				continue
			}
			frames = append(frames, frame)
		}
	}
	s.pending = nil
	return frames
}
func chunks(text string, limit int) []string {
	out := []string{}
	for utf8.RuneCountInString(text) > limit {
		cut := 0
		for i := 0; i < limit; i++ {
			_, size := utf8.DecodeRuneInString(text[cut:])
			cut += size
		}
		out = append(out, text[:cut])
		text = text[cut:]
	}
	return append(out, text)
}

// Welcome applies the limits of a new connection and reports the runtime status.
func (e *Engine) Welcome(w protocol.Welcome) {
	e.mu.Lock()
	e.ceiling = w.RunModeCeiling
	e.limits = result.Within(w.Limits.MaxAttachments, w.Limits.MaxFullTextAttachments, int64(w.Limits.MaxFileBytes))
	if w.Limits.TurnIdleTimeoutSeconds > 0 {
		e.options.IdleTimeout = time.Duration(w.Limits.TurnIdleTimeoutSeconds) * time.Second
	}
	e.mu.Unlock()
	e.runtimeStatus("")
}

// Reconnect resends unacknowledged results at once; the server reconciles
// running turns from hello.activeTurns.
func (e *Engine) Reconnect() {
	e.mu.Lock()
	defer e.mu.Unlock()
	now := e.options.Now()
	for _, ent := range e.entries {
		if ent.result != nil {
			_ = e.transport.Send(*ent.result)
			ent.attempt = 0
			ent.retryAt = now.Add(resultRetry[0])
		}
	}
}

// Disconnected cancels all turns when the server ended the connection for good.
func (e *Engine) Disconnected(reason string) {
	if reason == "deactivated" || reason == "banned" || reason == "replaced" {
		e.cancel()
	}
}
func (e *Engine) recordModel(model string) {
	e.mu.Lock()
	changed := model != "" && e.model != model
	if changed {
		e.model = model
	}
	e.mu.Unlock()
	if changed {
		e.runtimeStatus("")
	}
}

func (e *Engine) runtimeStatus(state string) {
	e.mu.Lock()
	if state != "" {
		e.runtimeState = state
	}
	if e.runtimeState == "" {
		e.runtimeState = "error"
	}
	status := protocol.RuntimeStatus{
		Kind:    e.options.Agent.Runtime,
		Version: e.version,
		Model:   e.model,
		RunMode: strictest(e.ceiling),
		State:   e.runtimeState,
		Detail:  e.runtimeDetail,
	}
	e.mu.Unlock()
	// Welcome sends the status again on every reconnect.
	_ = protocol.Send(e.transport, "runtimeStatus", "", status)
	if e.options.Runtime != nil {
		e.options.Runtime(status)
	}
}

// Configure applies a changed Agent configuration.
func (e *Engine) Configure(agent config.Agent) {
	e.mu.Lock()
	e.options.Agent = agent
	e.mu.Unlock()
	if configurable, ok := e.driver.(interface{ Configure(config.Agent) }); ok {
		configurable.Configure(agent)
	}
	e.runtimeStatus("")
}

// Status returns the number of active turns, the model and the last activity.
func (e *Engine) Status() map[string]any {
	e.mu.Lock()
	defer e.mu.Unlock()
	return map[string]any{"active": e.active, "model": e.model, "lastActivity": e.lastActivity.UTC().Format(protocol.TimeFormat)}
}

// Close stops all turns and the runtime.
func (e *Engine) Close() {
	e.cancel()
	_ = e.driver.Stop(context.Background())
	e.wg.Wait()
}
func strictest(values ...string) string {
	for _, v := range values {
		if strings.EqualFold(v, "restricted") {
			return "restricted"
		}
	}
	return "full"
}

// Settled includes pending results so a deferred local command lets its reply be acknowledged first.
func (e *Engine) Settled() bool {
	e.mu.Lock()
	defer e.mu.Unlock()
	return e.active == 0 && !e.pendingLocked()
}

// IdleFor reports whether no turn ran or waited for acknowledgement for the given duration.
func (e *Engine) IdleFor(duration time.Duration) bool {
	e.mu.Lock()
	defer e.mu.Unlock()
	return e.active == 0 && e.options.Now().Sub(e.lastActivity) >= duration && !e.pendingLocked()
}
func (e *Engine) pendingLocked() bool {
	for _, ent := range e.entries {
		if ent.result != nil {
			return true
		}
	}
	return false
}

// Runtime records the result of starting the runtime and reports it.
func (e *Engine) Runtime(info driver.Info, err error) {
	state := "ready"
	if err != nil {
		state = "error"
		var failure *protocol.Error
		if errors.As(err, &failure) {
			switch failure.Name {
			case "RUNTIME_NOT_FOUND":
				state = "notInstalled"
			case "RUNTIME_NOT_LOGGED_IN":
				state = "notLoggedIn"
			}
		}
	}
	// A failure replaces the detail; a working runtime keeps the driver's degradations, if any.
	detail := ""
	var failure *protocol.Error
	if errors.As(err, &failure) {
		detail = failure.Message
	} else if err != nil {
		detail = err.Error()
	} else if detailer, ok := e.driver.(driver.Detailer); ok {
		detail = detailer.RuntimeDetail()
	}
	e.mu.Lock()
	e.runtimeDetail = detail
	if info.Model != "" {
		e.model = info.Model
	}
	if info.Version != "" {
		e.version = info.Version
	}
	e.mu.Unlock()
	e.runtimeStatus(state)
}
