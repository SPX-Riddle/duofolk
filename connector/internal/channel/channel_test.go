package channel

import (
	"context"
	"sync"
	"testing"
	"time"

	"github.com/SPX-Riddle/duofolk/connector/internal/protocol"
	"github.com/SPX-Riddle/duofolk/connector/internal/testserver"
)

type handler struct {
	mu          sync.Mutex
	frames      []string
	active      []protocol.Locator
	disconnects []string
}

func (h *handler) Receive(f protocol.Frame) error {
	h.mu.Lock()
	defer h.mu.Unlock()
	h.frames = append(h.frames, f.Type)
	return nil
}
func (h *handler) Welcome(protocol.Welcome) {}
func (h *handler) Reconnect()               {}
func (h *handler) Disconnected(reason string) {
	h.mu.Lock()
	defer h.mu.Unlock()
	h.disconnects = append(h.disconnects, reason)
}
func (h *handler) ActiveTurns() []protocol.Locator {
	h.mu.Lock()
	defer h.mu.Unlock()
	return append([]protocol.Locator{}, h.active...)
}
func start(t *testing.T, s *testserver.Server, h *handler, ping time.Duration) (*Client, chan error, context.CancelFunc) {
	t.Helper()
	c := New(API{BaseURL: s.BaseURL(), Token: "dfa_test"}, "codex", "0.158.0")
	c.Handler = h
	c.Backoff = func(int, int) time.Duration { return time.Millisecond }
	if ping > 0 {
		c.PingInterval = ping
	}
	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan error, 1)
	go func() { done <- c.Run(ctx) }()
	return c, done, cancel
}
func next(t *testing.T, s *testserver.Server) *testserver.Peer {
	t.Helper()
	select {
	case p := <-s.Connections:
		return p
	case <-time.After(3 * time.Second):
		t.Fatal("no handshake")
		return nil
	}
}
func TestPrefixDeliveryAndPermanentClose(t *testing.T) {
	server := testserver.New("/nested/chat")
	defer server.Close()
	h := &handler{}
	_, done, cancel := start(t, server, h, 0)
	defer cancel()
	peer := next(t, server)
	for range 2 {
		if err := protocol.Send(peer, "turn", "", map[string]any{}); err != nil {
			t.Fatal(err)
		}
	}
	deadline := time.Now().Add(3 * time.Second)
	for {
		h.mu.Lock()
		n := len(h.frames)
		h.mu.Unlock()
		if n == 2 {
			break
		}
		if time.Now().After(deadline) {
			t.Fatal("frames not delivered")
		}
		time.Sleep(10 * time.Millisecond)
	}
	_ = peer.Close(4003)
	select {
	case err := <-done:
		if err == nil {
			t.Fatal("terminal close should be visible")
		}
	case <-time.After(3 * time.Second):
		t.Fatal("permanent close reconnected")
	}
}
func TestHelloAndPingReportActiveTurns(t *testing.T) {
	s := testserver.New("")
	defer s.Close()
	h := &handler{active: []protocol.Locator{
		{TurnType: "chat", ConversationID: "4201", TurnID: "7001"},
		{TurnType: "event", TurnID: "7001"},
	}}
	_, _, cancel := start(t, s, h, 20*time.Millisecond)
	defer cancel()
	p := next(t, s)
	hello, _ := protocol.Decode[struct {
		InstanceID  string             `json:"instanceId"`
		ActiveTurns []protocol.Locator `json:"activeTurns"`
		LastSeq     *string            `json:"lastSeq"`
	}](p.Hello)
	if len(hello.ActiveTurns) != 2 || hello.ActiveTurns[0].TurnType != "chat" ||
		hello.ActiveTurns[1].TurnType != "event" || hello.ActiveTurns[1].ConversationID != "" ||
		hello.ActiveTurns[0].TurnID != hello.ActiveTurns[1].TurnID || hello.LastSeq != nil {
		t.Fatal(hello)
	}
	select {
	case ping := <-p.Pings:
		v, _ := protocol.Decode[struct {
			ActiveTurns []protocol.Locator `json:"activeTurns"`
		}](ping)
		if len(v.ActiveTurns) != 2 || v.ActiveTurns[0] != hello.ActiveTurns[0] || v.ActiveTurns[1] != hello.ActiveTurns[1] {
			t.Fatal(v)
		}
	case <-time.After(3 * time.Second):
		t.Fatal("no ping")
	}
	h.mu.Lock()
	h.active = nil
	h.mu.Unlock()
	_ = p.Close(4010)
	again := next(t, s)
	second, _ := protocol.Decode[struct {
		InstanceID  string             `json:"instanceId"`
		ActiveTurns []protocol.Locator `json:"activeTurns"`
	}](again.Hello)
	if second.InstanceID != hello.InstanceID || second.ActiveTurns == nil || len(second.ActiveTurns) != 0 {
		t.Fatal(second)
	}
}
func TestRetryDelayStartsShortAndIsBounded(t *testing.T) {
	for range 50 {
		if d := RetryDelay(0, 1006); d < 500*time.Millisecond || d > time.Second {
			t.Fatal("first delay", d)
		}
		if d := RetryDelay(20, 1006); d < 30*time.Second || d > 60*time.Second {
			t.Fatal("bounded delay", d)
		}
		if d := RetryDelay(3, 4010); d > 5*time.Second {
			t.Fatal("server stopping delay", d)
		}
	}
}
func TestStableConnectionResetsBackoff(t *testing.T) {
	s := testserver.New("")
	defer s.Close()
	c := New(API{BaseURL: s.BaseURL()}, "codex", "0.158.0")
	c.Handler = &handler{}
	c.StableAfter = 20 * time.Millisecond
	attempts := make(chan int, 8)
	c.Backoff = func(attempt, _ int) time.Duration { attempts <- attempt; return time.Millisecond }
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	go func() { _ = c.Run(ctx) }()
	for want := range 2 {
		p := next(t, s)
		time.Sleep(50 * time.Millisecond)
		_ = p.Close(4010)
		if got := <-attempts; got != 0 {
			t.Fatal("stable connection", want, "kept backoff attempt", got)
		}
	}
}

// hello carries the update setting and the installed skill, read again for every connection.
func TestHelloCarriesClientMetadata(t *testing.T) {
	s := testserver.New("")
	defer s.Close()
	c := New(API{BaseURL: s.BaseURL(), Token: "dfa_test"}, "codex", "")
	c.Handler = &handler{}
	c.Backoff = func(int, int) time.Duration { return time.Millisecond }
	calls := 0
	c.Metadata = func(info *protocol.ClientInfo) {
		calls++
		enabled := false
		info.AutoUpdate = &enabled
		info.Skill = &protocol.SkillInfo{Name: "duofolk", ReleasedAtMs: int64(1700000000000 + calls)}
	}
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	go func() { _ = c.Run(ctx) }()
	hello, _ := protocol.Decode[struct {
		Client map[string]any `json:"client"`
	}](next(t, s).Hello)
	skill, _ := hello.Client["skill"].(map[string]any)
	if hello.Client["autoUpdate"] != false || skill["name"] != "duofolk" || skill["releasedAtMs"] != float64(1700000000001) {
		t.Fatal(hello.Client)
	}
}
