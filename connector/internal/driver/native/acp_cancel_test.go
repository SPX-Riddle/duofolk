package native

import (
	"context"
	"errors"
	"testing"

	"github.com/SPX-Riddle/duofolk/connector/internal/config"
	"github.com/SPX-Riddle/duofolk/connector/internal/driver"
	"github.com/SPX-Riddle/duofolk/connector/internal/rpc"
)

// Hermes 0.19.0 answers a prompt cancelled during a tool call with -32603 and keeps the native
// session busy, so a stop that ends in an error must give the session up.
func TestACPStopEndedByAnErrorIsUnconfirmed(t *testing.T) {
	internal := &rpc.Error{Code: -32603, Message: "Internal error"}
	for _, c := range []struct {
		name                    string
		promptErr               error
		viaContext, unconfirmed bool
	}{
		{"error after a stopped run", internal, true, true},
		{"error after cancel", internal, false, true},
		{"cancelled after a stopped run", nil, true, false},
		{"cancelled after cancel", nil, false, false},
	} {
		sessions, _ := savedSessions(t)
		r := &acpReplay{
			promptStarted: make(chan struct{}), promptGate: make(chan struct{}),
			promptErr: c.promptErr, stopReason: "cancelled",
		}
		a := &ACP{Options: Options{Agent: config.Agent{Runtime: "dsh"}, Sessions: sessions}, client: r}
		session, err := a.OpenSession(context.Background(), "context", "full")
		if err != nil {
			t.Fatal(err)
		}
		ctx, cancel := context.WithCancel(context.Background())
		go func() {
			<-r.promptStarted
			if c.viaContext {
				cancel()
			} else {
				_ = session.Cancel(context.Background())
			}
		}()
		out, err := session.Run(ctx, driver.Input{Message: "sleep 90"}, make(chan driver.Event, 8))
		cancel()
		if errors.Is(err, driver.ErrStopUnconfirmed) != c.unconfirmed {
			t.Fatal(c.name, err)
		}
		if !c.viaContext && !c.unconfirmed && (err != nil || !out.Cancelled) {
			t.Fatal(c.name, "a confirmed stop must end the turn as cancelled", out, err)
		}
	}
}
