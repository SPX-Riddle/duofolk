package engine

import (
	"context"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"github.com/SPX-Riddle/duofolk/connector/internal/attach"
	"github.com/SPX-Riddle/duofolk/connector/internal/driver"
	"github.com/SPX-Riddle/duofolk/connector/internal/protocol"
)

// slowDriver takes start to start and open to open a session; zero blocks until the deadline.
type slowDriver struct {
	*testDriver
	start, open time.Duration
}

func (d *slowDriver) Start(ctx context.Context) (driver.Info, error) {
	if err := wait(ctx, d.start); err != nil {
		return driver.Info{}, err
	}
	return d.testDriver.Start(ctx)
}
func (d *slowDriver) OpenSession(ctx context.Context, key, mode string) (driver.Session, error) {
	if err := wait(ctx, d.open); err != nil {
		return nil, err
	}
	return d.testDriver.OpenSession(ctx, key, mode)
}
func wait(ctx context.Context, d time.Duration) error {
	if d == 0 {
		<-ctx.Done()
		return ctx.Err()
	}
	select {
	case <-time.After(d):
		return nil
	case <-ctx.Done():
		return ctx.Err()
	}
}

func runPrepared(t *testing.T, d *slowDriver, files *attach.Transfer, o Options, frame protocol.Frame) (*Engine, *memoryTransport) {
	t.Helper()
	close(d.release)
	tr := &memoryTransport{}
	o.Agent.ID = "1"
	e := New(context.Background(), d, tr, files, o)
	t.Cleanup(e.Close)
	_ = e.Receive(frame)
	return e, tr
}
func awaitResult(t *testing.T, tr *memoryTransport) protocol.Result {
	t.Helper()
	waitFor(t, "result", func() bool { return len(tr.results()) == 1 })
	return tr.results()[0]
}

// The engine's limits are scaled down: the steps outlast the old 30- and 120-second limits.
func TestSlowPreparationWaitsWithinTheIdleTimeout(t *testing.T) {
	e := New(context.Background(), newDriver(nil), &memoryTransport{}, nil, Options{})
	defer e.Close()
	if e.options.AttachmentTimeout != 30*time.Second || e.options.IdleTimeout != 600*time.Second {
		t.Fatal("default limits", e.options.AttachmentTimeout, e.options.IdleTimeout)
	}
	d := &slowDriver{testDriver: newDriver(nil), start: 40 * time.Millisecond, open: 150 * time.Millisecond}
	_, tr := runPrepared(t, d, nil, Options{AttachmentTimeout: 30 * time.Millisecond, IdleTimeout: 2 * time.Second}, turn("7001", "4201"))
	if r := awaitResult(t, tr); r.Outcome != "replied" || r.Reply.Text != "hello 7001" {
		t.Fatal("a slow runtime failed within the idle timeout", r)
	}
}

func TestPreparationLongerThanTheIdleTimeoutFails(t *testing.T) {
	cases := []struct {
		name   string
		driver *slowDriver
	}{
		{"start", &slowDriver{testDriver: newDriver(nil)}},
		{"session", &slowDriver{testDriver: newDriver(nil), start: 30 * time.Millisecond}},
	}
	for _, c := range cases {
		t.Run(c.name, func(t *testing.T) {
			_, tr := runPrepared(t, c.driver, nil, Options{IdleTimeout: 60 * time.Millisecond}, turn("7001", "4201"))
			r := awaitResult(t, tr)
			if r.Outcome != "failed" || r.Error == nil || r.Error.Code != protocol.ErrorCodes["IDLE_TIMEOUT"] {
				t.Fatal(r.Error)
			}
			if discarded := c.driver.discarded(); len(discarded) != 0 {
				t.Fatal("a turn without a session discarded", discarded)
			}
		})
	}
}

func TestCancelWhilePreparing(t *testing.T) {
	cases := []struct {
		name   string
		driver *slowDriver
	}{
		{"start", &slowDriver{testDriver: newDriver(nil)}},
		{"session", &slowDriver{testDriver: newDriver(nil), start: time.Millisecond}},
	}
	for _, c := range cases {
		t.Run(c.name, func(t *testing.T) {
			e, tr := runPrepared(t, c.driver, nil, Options{IdleTimeout: time.Minute}, turn("7001", "4201"))
			time.Sleep(20 * time.Millisecond)
			e.Cancel(locator("4201", "7001"))
			if r := awaitResult(t, tr); r.Outcome != "cancelled" || r.Error != nil {
				t.Fatal(r)
			}
		})
	}
}

func TestAttachmentDownloadKeepsItsOwnLimit(t *testing.T) {
	server := httptest.NewServer(http.HandlerFunc(func(_ http.ResponseWriter, r *http.Request) { <-r.Context().Done() }))
	defer server.Close()
	v := protocol.Turn{TurnType: "chat", TurnID: "7001", ContextKey: "ctx-4201"}
	v.Conversation.ID = "4201"
	v.Conversation.Kind = "direct"
	v.Trigger.MessageID = "5001"
	v.Trigger.ConversationSeq = "88"
	v.Trigger.SenderID = "901"
	v.Trigger.SentAt = protocol.UTC(time.Date(2026, 10, 1, 8, 0, 0, 0, time.UTC))
	v.Prompt.Version = "2026.10.1"
	v.Prompt.Message = "read {{attachment:1}}"
	v.Attachments = []protocol.Attachment{{
		ID: "1", Name: "report.txt", URL: server.URL, Size: 5, SHA256: strings.Repeat("0", 64),
		ExpiresAt: protocol.UTC(time.Now().Add(time.Hour)),
	}}
	d := &slowDriver{testDriver: newDriver(nil), start: time.Millisecond, open: time.Millisecond}
	o := Options{AttachmentTimeout: 50 * time.Millisecond, IdleTimeout: time.Minute}
	_, tr := runPrepared(t, d, &attach.Transfer{Root: t.TempDir()}, o, mustFrame("turn", "", v))
	if r := awaitResult(t, tr); r.Outcome != "failed" || r.Error == nil || r.Error.Code != protocol.ErrorCodes["ATTACHMENT_UNAVAILABLE"] {
		t.Fatal(r.Error)
	}
}
