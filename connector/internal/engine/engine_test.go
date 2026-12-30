package engine

import (
	"bytes"
	"context"
	"errors"
	"io"
	"log/slog"
	"os"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"
	"unicode/utf8"

	"github.com/SPX-Riddle/duofolk/connector/internal/config"
	"github.com/SPX-Riddle/duofolk/connector/internal/driver"
	"github.com/SPX-Riddle/duofolk/connector/internal/protocol"
	"github.com/SPX-Riddle/duofolk/connector/internal/rpc"
)

type memoryTransport struct {
	mu     sync.Mutex
	frames []protocol.Frame
}

func (m *memoryTransport) Send(f protocol.Frame) error {
	m.mu.Lock()
	defer m.mu.Unlock()
	m.frames = append(m.frames, f)
	return nil
}
func (m *memoryTransport) of(kind string) []protocol.Frame {
	m.mu.Lock()
	defer m.mu.Unlock()
	var out []protocol.Frame
	for _, f := range m.frames {
		if f.Type == kind {
			out = append(out, f)
		}
	}
	return out
}
func (m *memoryTransport) results() []protocol.Result {
	var out []protocol.Result
	for _, f := range m.of("turnResult") {
		r, _ := protocol.Decode[protocol.Result](f)
		out = append(out, r)
	}
	return out
}

// script drives one session run: it may emit events and block until released.
type script func(ctx context.Context, events chan<- driver.Event, release <-chan struct{}) (driver.Outcome, error)

type testDriver struct {
	started chan string
	release chan struct{}
	script  script
	// byKey overrides script for the sessions of one context key.
	byKey    map[string]script
	stops    atomic.Int32
	mu       sync.Mutex
	discards []string
}

func newDriver(s script) *testDriver {
	return &testDriver{started: make(chan string, 16), release: make(chan struct{}), script: s}
}
func (d *testDriver) Start(context.Context) (driver.Info, error) {
	return driver.Info{LoggedIn: true}, nil
}
func (d *testDriver) OpenSession(_ context.Context, key, _ string) (driver.Session, error) {
	return &testSession{d: d, key: key}, nil
}
func (d *testDriver) Stop(context.Context) error { d.stops.Add(1); return nil }
func (d *testDriver) Discard(key string) error {
	d.mu.Lock()
	defer d.mu.Unlock()
	d.discards = append(d.discards, key)
	return nil
}
func (d *testDriver) discarded() []string {
	d.mu.Lock()
	defer d.mu.Unlock()
	return append([]string(nil), d.discards...)
}

type testSession struct {
	d   *testDriver
	key string
}

func (s *testSession) Run(ctx context.Context, in driver.Input, events chan<- driver.Event) (driver.Outcome, error) {
	s.d.started <- s.key
	if run := s.d.byKey[s.key]; run != nil {
		return run(ctx, events, s.d.release)
	}
	if s.d.script != nil {
		return s.d.script(ctx, events, s.d.release)
	}
	select {
	case <-ctx.Done():
		return driver.Outcome{}, ctx.Err()
	case <-s.d.release:
		return driver.Outcome{Text: in.Message}, nil
	}
}
func (s *testSession) Cancel(context.Context) error { return nil }

func turn(id, conversation string) protocol.Frame {
	v := protocol.Turn{TurnType: "chat", TurnID: id, ContextKey: "ctx-" + conversation}
	v.Conversation.ID = conversation
	v.Conversation.Kind = "direct"
	v.Trigger.MessageID = "5001"
	v.Trigger.ConversationSeq = "88"
	v.Trigger.SenderID = "901"
	v.Trigger.SentAt = protocol.UTC(time.Date(2026, 10, 1, 8, 0, 0, 0, time.UTC))
	v.Prompt.Version = "2026.10.1"
	v.Prompt.Message = "hello " + id
	frame := mustFrame("turn", "", v)
	decoded, err := protocol.Decode[protocol.Turn](frame)
	if err != nil {
		panic(err)
	}
	if err = decoded.Validate(); err != nil {
		panic(err)
	}
	return frame
}
func locator(conversation, id string) protocol.Locator {
	return protocol.Locator{TurnType: "chat", ConversationID: conversation, TurnID: id}
}
func newEngine(t *testing.T, d *testDriver, o Options) (*Engine, *memoryTransport) {
	t.Helper()
	tr := &memoryTransport{}
	o.Agent = config.Agent{ID: "1", Runtime: "codex"}
	e := New(context.Background(), d, tr, nil, o)
	t.Cleanup(e.Close)
	return e, tr
}
func waitFor(t *testing.T, what string, check func() bool) {
	t.Helper()
	deadline := time.Now().Add(3 * time.Second)
	for !check() {
		if time.Now().After(deadline) {
			t.Fatal("timed out waiting for", what)
		}
		time.Sleep(5 * time.Millisecond)
	}
}
func started(t *testing.T, d *testDriver) string {
	t.Helper()
	select {
	case key := <-d.started:
		return key
	case <-time.After(3 * time.Second):
		t.Fatal("turn did not start")
		return ""
	}
}

func TestEveryTurnIsAcknowledgedAndRunsWithoutLocalQueue(t *testing.T) {
	d := newDriver(nil)
	e, tr := newEngine(t, d, Options{})
	for i, id := range []string{"7001", "7002", "7003"} {
		conversation := []string{"4201", "4202", "4201"}[i]
		if err := e.Receive(turn(id, conversation)); err != nil {
			t.Fatal(err)
		}
	}
	for range 3 {
		started(t, d)
	}
	acks := tr.of("ack")
	if len(acks) != 3 {
		t.Fatal("each turn must be acknowledged once", len(acks))
	}
	if got := e.ActiveTurns(); len(got) != 3 {
		t.Fatal("running turns are active", got)
	}
	_ = e.Receive(turn("7001", "4201"))
	if len(tr.of("ack")) != 4 {
		t.Fatal("duplicate turn must be acknowledged again")
	}
	select {
	case <-d.started:
		t.Fatal("duplicate turn ran again")
	case <-time.After(50 * time.Millisecond):
	}
	close(d.release)
	waitFor(t, "results", func() bool { return len(tr.results()) == 3 })
}
func TestResultIsRetriedUntilAcknowledgedAndStaysActive(t *testing.T) {
	d := newDriver(nil)
	now := time.Now()
	var clock atomic.Int64
	clock.Store(now.UnixNano())
	e, tr := newEngine(t, d, Options{Now: func() time.Time { return time.Unix(0, clock.Load()) }})
	_ = e.Receive(turn("7001", "4201"))
	started(t, d)
	close(d.release)
	waitFor(t, "result", func() bool { return len(tr.results()) == 1 })
	if got := e.ActiveTurns(); len(got) != 1 || got[0] != locator("4201", "7001") {
		t.Fatal("unacknowledged result must stay active", got)
	}
	clock.Store(now.Add(6 * time.Second).UnixNano())
	e.retry()
	if len(tr.results()) != 2 {
		t.Fatal("result was not retried after backoff")
	}
	e.retry()
	if len(tr.results()) != 2 {
		t.Fatal("result retried before the next backoff")
	}
	e.Reconnect()
	if len(tr.results()) != 3 {
		t.Fatal("reconnect must resend at once")
	}
	_ = e.Receive(mustFrame("resultAck", "", locator("4201", "7001")))
	if got := e.ActiveTurns(); len(got) != 0 {
		t.Fatal("acknowledged result is still active", got)
	}
	clock.Store(now.Add(time.Hour).UnixNano())
	e.retry()
	if len(tr.results()) != 3 {
		t.Fatal("acknowledged result was resent")
	}
}
func TestCancelIsConfirmedByCancelledResult(t *testing.T) {
	d := newDriver(nil)
	e, tr := newEngine(t, d, Options{})
	_ = e.Receive(turn("7001", "4201"))
	started(t, d)
	_ = e.Receive(mustFrame("cancelTurn", "", map[string]string{"turnType": "chat", "conversationId": "4201", "turnId": "7001", "reason": "senderRequested"}))
	waitFor(t, "cancelled result", func() bool { return len(tr.results()) == 1 })
	if r := tr.results()[0]; r.Outcome != "cancelled" || r.Reply != nil || r.Error != nil {
		t.Fatal(r)
	}
	_ = e.Receive(mustFrame("cancelTurn", "", map[string]string{"turnType": "chat", "conversationId": "4201", "turnId": "7001", "reason": "senderRequested"}))
	if len(tr.results()) != 2 {
		t.Fatal("repeated cancel must resend the stored result")
	}
	_ = e.Receive(mustFrame("cancelTurn", "", map[string]string{"turnType": "chat", "conversationId": "4201", "turnId": "9999", "reason": "senderRequested"}))
	if len(tr.results()) != 2 || len(tr.of("cancelTurnAck")) != 0 {
		t.Fatal("unknown cancel needs no answer")
	}
}
func TestTurnLifecycleIsLoggedWithoutMessageText(t *testing.T) {
	var mu sync.Mutex
	var buf bytes.Buffer
	logger := slog.New(slog.NewJSONHandler(lockedWriter{&mu, &buf}, nil))
	d := newDriver(nil)
	e, tr := newEngine(t, d, Options{Logger: logger})
	_ = e.Receive(turn("7001", "4201"))
	started(t, d)
	_ = e.Receive(mustFrame("cancelTurn", "", map[string]string{"turnType": "chat", "conversationId": "4201", "turnId": "7001", "reason": "senderRequested"}))
	waitFor(t, "cancelled result", func() bool { return len(tr.results()) == 1 })
	mu.Lock()
	logs := buf.String()
	mu.Unlock()
	for _, want := range []string{`"msg":"turn received"`, `"msg":"turn stop requested"`, `"msg":"turn finished"`, `"outcome":"cancelled"`, `"turnId":"7001"`, `"agentId":"1"`} {
		if !strings.Contains(logs, want) {
			t.Fatal("missing", want, logs)
		}
	}
	if strings.Contains(logs, "hello 7001") {
		t.Fatal("message text was logged")
	}
}

type lockedWriter struct {
	mu *sync.Mutex
	w  io.Writer
}

func (l lockedWriter) Write(p []byte) (int, error) {
	l.mu.Lock()
	defer l.mu.Unlock()
	return l.w.Write(p)
}

// A runtime that ignores a stop must not take the Agent's other conversations down with it.
func TestUnconfirmedStopDiscardsOnlyItsSessionAndOtherTurnsFinish(t *testing.T) {
	stuck := make(chan struct{})
	t.Cleanup(func() { close(stuck) })
	d := newDriver(nil)
	d.byKey = map[string]script{
		"ctx-4201": func(context.Context, chan<- driver.Event, <-chan struct{}) (driver.Outcome, error) {
			<-stuck // ignores the stop
			return driver.Outcome{Text: "late"}, nil
		},
	}
	e, tr := newEngine(t, d, Options{StopWait: 20 * time.Millisecond})
	_ = e.Receive(turn("7001", "4201"))
	_ = e.Receive(turn("7002", "4202"))
	started(t, d)
	started(t, d)
	e.Cancel(locator("4201", "7001"))
	waitFor(t, "cancelled result", func() bool { return len(tr.results()) == 1 })
	if r := tr.results()[0]; r.TurnID != "7001" || r.Outcome != "cancelled" || r.Reply != nil {
		t.Fatal(r)
	}
	if got := d.discarded(); len(got) != 1 || got[0] != "ctx-4201" {
		t.Fatal("only the stopped conversation's native session is discarded", got)
	}
	close(d.release)
	waitFor(t, "the other turn", func() bool { return len(tr.results()) == 2 })
	if r := tr.results()[1]; r.TurnID != "7002" || r.Outcome != "replied" || r.Reply.Text != "hello 7002" {
		t.Fatal("the other conversation was affected", r)
	}
	if d.stops.Load() != 0 {
		t.Fatal("the runtime of the Agent's other conversations was stopped")
	}
}

func TestConfirmedStopKeepsTheNativeSession(t *testing.T) {
	d := newDriver(nil)
	e, tr := newEngine(t, d, Options{StopWait: time.Second})
	_ = e.Receive(turn("7001", "4201"))
	started(t, d)
	e.Cancel(locator("4201", "7001"))
	waitFor(t, "cancelled result", func() bool { return len(tr.results()) == 1 })
	if tr.results()[0].Outcome != "cancelled" || len(d.discarded()) != 0 || d.stops.Load() != 0 {
		t.Fatal(tr.results()[0], d.discarded(), d.stops.Load())
	}
}
func TestSilentRuntimeFailsAfterIdleTimeout(t *testing.T) {
	d := newDriver(func(ctx context.Context, _ chan<- driver.Event, _ <-chan struct{}) (driver.Outcome, error) {
		<-ctx.Done()
		return driver.Outcome{}, ctx.Err()
	})
	e, tr := newEngine(t, d, Options{IdleTimeout: 50 * time.Millisecond, StopWait: 20 * time.Millisecond})
	_ = e.Receive(turn("7001", "4201"))
	waitFor(t, "idle failure", func() bool { return len(tr.results()) == 1 })
	if r := tr.results()[0]; r.Outcome != "failed" || r.Error == nil || r.Error.Code != protocol.ErrorCodes["IDLE_TIMEOUT"] {
		t.Fatal(r)
	}
}
func TestRunningToolPausesIdleTimeout(t *testing.T) {
	d := newDriver(func(ctx context.Context, events chan<- driver.Event, _ <-chan struct{}) (driver.Outcome, error) {
		events <- driver.Event{Kind: driver.Tool, Phase: driver.ToolStart}
		select {
		case <-time.After(200 * time.Millisecond): // a silent build, longer than the idle limit
		case <-ctx.Done():
			return driver.Outcome{}, ctx.Err()
		}
		events <- driver.Event{Kind: driver.Tool, Phase: driver.ToolEnd}
		return driver.Outcome{Text: "built"}, nil
	})
	e, tr := newEngine(t, d, Options{IdleTimeout: 50 * time.Millisecond})
	_ = e.Receive(turn("7001", "4201"))
	waitFor(t, "result", func() bool { return len(tr.results()) == 1 })
	if r := tr.results()[0]; r.Outcome != "replied" || r.Reply.Text != "built" {
		t.Fatal(r)
	}
}
func TestWelcomeSetsIdleTimeout(t *testing.T) {
	d := newDriver(func(ctx context.Context, _ chan<- driver.Event, _ <-chan struct{}) (driver.Outcome, error) {
		<-ctx.Done()
		return driver.Outcome{}, ctx.Err()
	})
	e, tr := newEngine(t, d, Options{StopWait: 20 * time.Millisecond})
	var w protocol.Welcome
	w.RunModeCeiling = "full"
	w.Limits.TurnIdleTimeoutSeconds = 1
	e.Welcome(w)
	_ = e.Receive(turn("7001", "4201"))
	waitFor(t, "idle failure", func() bool { return len(tr.results()) == 1 })
}
func TestEventsAreAppendOnlyBatchedAndHideControlLines(t *testing.T) {
	d := newDriver(func(ctx context.Context, events chan<- driver.Event, _ <-chan struct{}) (driver.Outcome, error) {
		events <- driver.Event{Kind: driver.Reasoning, Text: "think "}
		events <- driver.Event{Kind: driver.Reasoning, Text: "more"}
		events <- driver.Event{Kind: driver.Tool, Phase: driver.ToolStart}
		events <- driver.Event{Kind: driver.Tool, Phase: driver.ToolEnd}
		events <- driver.Event{Kind: driver.Text, Text: "first line\nATTACH: /secret/path\nsec"}
		events <- driver.Event{Kind: driver.Text, Text: "ond line\n"}
		time.Sleep(3 * batchInterval)
		return driver.Outcome{Text: "first line\nsecond line\n"}, nil
	})
	e, tr := newEngine(t, d, Options{})
	_ = e.Receive(turn("7001", "4201"))
	waitFor(t, "result", func() bool { return len(tr.results()) == 1 })
	type event struct {
		StreamType string `json:"streamType"`
		StreamSeq  string `json:"streamSeq"`
		Text       string `json:"text"`
	}
	text := ""
	seqs := map[string][]string{}
	for _, f := range tr.of("turnEvent") {
		v, _ := protocol.Decode[event](f)
		seqs[v.StreamType] = append(seqs[v.StreamType], v.StreamSeq)
		if v.StreamType == "text" {
			text += v.Text
		}
	}
	if strings.Contains(text, "ATTACH") || text != "first line\nsecond line" {
		t.Fatalf("unsafe or incomplete text stream %q", text)
	}
	if len(seqs["thinking"]) != 1 || seqs["thinking"][0] != "1" || len(seqs["tool"]) != 1 || seqs["tool"][0] != "2" {
		t.Fatal("process events must be batched and share one counter", seqs)
	}
	if seqs["text"][0] != "1" {
		t.Fatal("text keeps its own counter", seqs)
	}
}

func TestRuntimeErrorTextIsForwardedVerbatim(t *testing.T) {
	for raw, expected := range map[error]string{
		errors.New("failed to read rollout: permission denied"):                      "failed to read rollout: permission denied",
		&rpc.Error{Code: -32000, Message: "usage limit reached; try again at 11:00"}: "usage limit reached; try again at 11:00",
	} {
		d := newDriver(func(context.Context, chan<- driver.Event, <-chan struct{}) (driver.Outcome, error) {
			return driver.Outcome{}, raw
		})
		e, tr := newEngine(t, d, Options{})
		_ = e.Receive(turn("7001", "4201"))
		waitFor(t, "failed result", func() bool { return len(tr.results()) == 1 })
		if r := tr.results()[0]; r.Outcome != "failed" || r.Error == nil || r.Error.Message != expected {
			t.Fatal(r.Error)
		}
	}
}

func TestOpenClawFailureGetsGatewayAdviceInTheOwnersLanguage(t *testing.T) {
	d := newDriver(func(context.Context, chan<- driver.Event, <-chan struct{}) (driver.Outcome, error) {
		return driver.Outcome{}, errors.Join(&rpc.Error{Code: -32603, Message: "Internal error"}, driver.ErrOpenClawGateway)
	})
	e, tr := newEngine(t, d, Options{})
	v := protocol.Turn{TurnType: "chat", TurnID: "7001", ContextKey: "ctx-4201", OwnerLanguage: "zh-CN"}
	v.Conversation.ID, v.Conversation.Kind, v.Prompt.Message = "4201", "direct", "hello"
	v.Trigger.MessageID = "5001"
	v.Trigger.ConversationSeq = "88"
	v.Trigger.SenderID = "901"
	v.Trigger.SentAt = protocol.UTC(time.Date(2026, 10, 1, 8, 0, 0, 0, time.UTC))
	v.Prompt.Version = "2026.10.1"
	_ = e.Receive(mustFrame("turn", "", v))
	waitFor(t, "failed result", func() bool { return len(tr.results()) == 1 })
	expected := "Internal error\n\n请检查 OpenClaw Gateway 是否在运行，或运行 `duofolk doctor` 排查。"
	if r := tr.results()[0]; r.Error == nil || r.Error.Message != expected || r.Error.Code != protocol.ErrorCodes["RUNTIME_CRASHED"] {
		t.Fatal(r.Error)
	}
}

func TestLongStreamedReplyCostsWorkProportionalToNewText(t *testing.T) {
	// A long reply arrives in many small events. The preview must examine only the new text of
	// each event, never the reply accumulated so far; the full reply still reaches the result.
	const events, size = 1500, 200
	// Temporary files go to the test's own directory, which must stay empty: without an uploader no copy of the
	// reply is written.
	temp := t.TempDir()
	t.Setenv("TMPDIR", temp)
	line := strings.Repeat("a", size-1) + "\n"
	d := newDriver(func(ctx context.Context, out chan<- driver.Event, _ <-chan struct{}) (driver.Outcome, error) {
		for range events {
			select {
			case out <- driver.Event{Kind: driver.Text, Text: line}:
			case <-ctx.Done():
				return driver.Outcome{}, ctx.Err()
			}
		}
		return driver.Outcome{Text: strings.Repeat(line, events)}, nil
	})
	e, tr := newEngine(t, d, Options{})
	_ = e.Receive(turn("7001", "4201"))
	waitFor(t, "result", func() bool { return len(tr.results()) == 1 })
	// Without an uploader the full reply cannot be attached, so the turn fails instead of
	// publishing a truncated reply; the preview stays a prefix of the reply.
	if r := tr.results()[0]; r.Outcome != "failed" || r.Reply != nil || r.Error == nil || r.Error.Name != "MESSAGE_TOO_LONG" && r.Error.Code != protocol.ErrorCodes["MESSAGE_TOO_LONG"] {
		t.Fatalf("a long reply without its full copy must fail: %+v", r)
	}
	text := ""
	for _, v := range streamOf(tr) {
		if v.StreamType == "text" {
			text += v.Text
		}
	}
	// The preview is capped at the protocol limit and never exceeds the reply.
	if text == "" || utf8.RuneCountInString(text) > protocol.MaxTextCodePoints || !strings.HasPrefix(strings.Repeat(line, events), text) {
		t.Fatalf("preview of %d runes is not a prefix of the reply", utf8.RuneCountInString(text))
	}
	if left, err := os.ReadDir(temp); err != nil || len(left) != 0 {
		t.Fatal("temporary files left behind:", left, err)
	}
}

func TestTurnOutcomeUpdatesRuntimeStatusModelOnlyWhenChanged(t *testing.T) {
	var turnIndex atomic.Int32
	models := []string{"claude-sonnet", "claude-sonnet", "claude-opus"}
	d := newDriver(func(context.Context, chan<- driver.Event, <-chan struct{}) (driver.Outcome, error) {
		i := int(turnIndex.Add(1)) - 1
		return driver.Outcome{Text: "ok", Model: models[i]}, nil
	})
	e, tr := newEngine(t, d, Options{})

	for i, id := range []string{"7001", "7002", "7003"} {
		_ = e.Receive(turn(id, "4201"))
		waitFor(t, "result "+id, func() bool { return len(tr.results()) == i+1 })
	}

	var reported []string
	for _, f := range tr.of("runtimeStatus") {
		s, _ := protocol.Decode[protocol.RuntimeStatus](f)
		reported = append(reported, s.Model)
	}
	// Start runs once per turn (3 frames); recordModel adds one frame on the 1st turn ("" -> claude-sonnet)
	// and one on the 3rd turn (claude-sonnet -> claude-opus), without clearing or duplicating on the 2nd turn.
	expected := []string{"", "claude-sonnet", "claude-sonnet", "claude-sonnet", "claude-opus"}
	if len(reported) != len(expected) {
		t.Fatalf("runtimeStatus models = %v, want %v", reported, expected)
	}
	for i := range expected {
		if reported[i] != expected[i] {
			t.Fatalf("runtimeStatus models = %v, want %v", reported, expected)
		}
	}
	if got := e.Status()["model"]; got != "claude-opus" {
		t.Fatalf("engine status model = %v, want claude-opus", got)
	}
}

func TestStreamReplaceEmitsReset(t *testing.T) {
	v := protocol.Turn{TurnType: "chat", TurnID: "7001", ContextKey: "ctx-4201"}
	v.Conversation.ID = "4201"
	s := newStream(v)
	s.add(driver.Event{Kind: driver.Text, Text: "draft\n"})
	s.add(driver.Event{Kind: driver.Text, Text: "final\n", Replace: true})
	frames := s.flush()
	if len(frames) != 2 {
		t.Fatalf("frames = %d, want 2", len(frames))
	}
	replaced, err := protocol.Decode[protocol.TurnEvent](frames[1])
	if err != nil {
		t.Fatal(err)
	}
	if !replaced.Reset || replaced.Kind != "text" || replaced.Text != "final" {
		t.Fatalf("replacement event = %+v", replaced)
	}
}

func mustFrame(kind, id string, data any) protocol.Frame {
	frame, err := protocol.NewFrame(kind, id, data)
	if err != nil {
		panic(err)
	}
	return frame
}
