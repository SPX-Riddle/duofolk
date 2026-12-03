package native

import (
	"context"
	"encoding/json"
	"errors"
	"sync"
	"testing"
	"time"

	"github.com/SPX-Riddle/duofolk/connector/internal/driver"
	"github.com/SPX-Riddle/duofolk/connector/internal/rpc"
)

// busyRPC rejects the first busy prompts (all of them when busy is negative) the way Kimi does
// while it runs a turn of its own; background makes each rejected attempt overlap that turn's output.
type busyRPC struct {
	mu         sync.Mutex
	busy       int
	background bool
	err        error
	prompts    int
	cancels    int
	handler    func(rpc.Message)
}

var agentBusy = &rpc.Error{Code: -32600, Message: "Agent is busy", Data: json.RawMessage(`{"code":"turn.agent_busy"}`)}

func (r *busyRPC) update(kind, text string) {
	data, _ := json.Marshal(map[string]any{"sessionId": "session", "update": map[string]any{
		"sessionUpdate": kind, "toolCallId": "background-tool", "status": "in_progress",
		"content": map[string]string{"type": "text", "text": text},
	}})
	r.mu.Lock()
	handler := r.handler
	r.mu.Unlock()
	handler(rpc.Message{Method: "session/update", Params: data})
}

func (r *busyRPC) Call(_ context.Context, method string, _, response any) error {
	if method != "session/prompt" {
		return errors.New("unexpected method " + method)
	}
	r.mu.Lock()
	r.prompts++
	busy := r.busy != 0
	if r.busy > 0 {
		r.busy--
	}
	r.mu.Unlock()
	if r.err != nil {
		return r.err
	}
	if busy {
		if r.background {
			r.update("tool_call", "")
			r.update("agent_message_chunk", "background report")
		}
		return agentBusy
	}
	r.update("agent_message_chunk", "answer")
	return json.Unmarshal([]byte(`{"stopReason":"end_turn"}`), response)
}
func (r *busyRPC) Notify(method string, _ any) error {
	r.mu.Lock()
	defer r.mu.Unlock()
	if method == "session/cancel" {
		r.cancels++
	}
	return nil
}
func (r *busyRPC) Handle(_ string, handler func(rpc.Message)) {
	r.mu.Lock()
	defer r.mu.Unlock()
	if handler != nil {
		r.handler = handler
	}
}
func (r *busyRPC) Done() <-chan struct{} { return nil }
func (r *busyRPC) Close() error          { return nil }

func (r *busyRPC) counts() (prompts, cancels int) {
	r.mu.Lock()
	defer r.mu.Unlock()
	return r.prompts, r.cancels
}

func busySession(r *busyRPC, code string) *acpSession {
	return &acpSession{client: r, id: "session", owner: &ACP{}, profile: acpProfile{BusyCode: code}, rejected: make(chan struct{}, 1)}
}

func withBusyRetryWait(t *testing.T, wait time.Duration) {
	t.Helper()
	original := busyRetryWait
	busyRetryWait = wait
	t.Cleanup(func() { busyRetryWait = original })
}

func TestACPRetriesAPromptWhileTheRuntimeRunsItsOwnTurn(t *testing.T) {
	withBusyRetryWait(t, time.Millisecond)
	r := &busyRPC{busy: 2, background: true}
	events := make(chan driver.Event, 64)
	out, err := busySession(r, "turn.agent_busy").Run(context.Background(), driver.Input{Message: "task"}, events)
	prompts, cancels := r.counts()
	if err != nil || out.Text != "answer" || prompts != 3 || cancels != 0 {
		t.Fatal("the prompt must be sent again until the runtime takes it", out.Text, err, prompts, cancels)
	}
	close(events)
	open := 0
	for event := range events {
		switch event.Phase {
		case driver.ToolStart:
			open++
		case driver.ToolEnd:
			open--
		}
	}
	if open != 0 {
		t.Fatal("a tool of the runtime's own turn was left open", open)
	}
}

func TestACPCancelEndsTheWaitForTheRuntimesOwnTurn(t *testing.T) {
	withBusyRetryWait(t, time.Hour)
	for _, viaContext := range []bool{true, false} {
		r := &busyRPC{busy: -1}
		s := busySession(r, "turn.agent_busy")
		ctx, cancel := context.WithCancel(context.Background())
		events := make(chan driver.Event, 64)
		type result struct {
			out driver.Outcome
			err error
		}
		done := make(chan result, 1)
		go func() {
			out, err := s.Run(ctx, driver.Input{Message: "task"}, events)
			done <- result{out, err}
		}()
		deadline := time.Now().Add(5 * time.Second)
		for {
			s.mu.Lock()
			waiting := s.waiting
			s.mu.Unlock()
			if waiting {
				break
			}
			if time.Now().After(deadline) {
				t.Fatal("the prompt never waited")
			}
			time.Sleep(time.Millisecond)
		}
		r.update("agent_message_chunk", "background report")
		if viaContext {
			cancel()
		} else {
			_ = s.Cancel(context.Background())
		}
		select {
		case got := <-done:
			cancelled := errors.Is(got.err, context.Canceled) || got.err == nil && got.out.Cancelled
			if !cancelled || got.out.Text != "" {
				t.Fatal("the waiting turn must end as cancelled", viaContext, got.out, got.err)
			}
		case <-time.After(time.Second):
			t.Fatal("cancel did not end the wait", viaContext)
		}
		cancel()
		if len(events) != 0 {
			t.Fatal("the runtime's own turn produced events", viaContext, len(events))
		}
		if prompts, cancels := r.counts(); prompts != 1 || cancels != 0 {
			t.Fatal("a waiting prompt must not cancel the runtime's own turn", viaContext, prompts, cancels)
		}
	}
}

func TestACPBusyRetryNeedsTheProfileCode(t *testing.T) {
	withBusyRetryWait(t, time.Millisecond)
	other := &rpc.Error{Code: -32600, Message: "Session was updated", Data: json.RawMessage(`{"code":"session.stale"}`)}
	for name, c := range map[string]struct {
		code string
		r    *busyRPC
	}{
		"other error":        {"turn.agent_busy", &busyRPC{err: other}},
		"no busy code":       {"", &busyRPC{busy: 1}},
		"error without data": {"turn.agent_busy", &busyRPC{err: &rpc.Error{Code: -32603, Message: "failed"}}},
	} {
		_, err := busySession(c.r, c.code).Run(context.Background(), driver.Input{Message: "task"}, make(chan driver.Event, 64))
		var rejected *rpc.Error
		if prompts, _ := c.r.counts(); !errors.As(err, &rejected) || prompts != 1 {
			t.Fatal(name, "must fail without a retry", err, prompts)
		}
	}
}
