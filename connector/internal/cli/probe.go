package cli

import (
	"context"
	"errors"
	"strings"

	"github.com/SPX-Riddle/duofolk/connector/internal/catalog"
	"github.com/SPX-Riddle/duofolk/connector/internal/driver"
	"github.com/SPX-Riddle/duofolk/connector/internal/protocol"
)

// ACP initialization can succeed without provider credentials. Confirm model
// access before exchanging an onboarding code, using an isolated read-only turn.
func probeRuntime(ctx context.Context, d driver.Driver, kind string, native bool) (driver.Info, error) {
	info, err := d.Start(ctx)
	if err != nil {
		return info, err
	}
	if !info.LoggedIn {
		return info, protocol.Fail("RUNTIME_NOT_LOGGED_IN", "authenticate the selected runtime before connecting")
	}
	s, err := openPreflightSession(ctx, d)
	if err != nil {
		return info, err
	}
	if r, _ := catalog.Lookup(kind); !native || !r.ACP {
		return info, nil
	}
	events := make(chan driver.Event, 64)
	drainCtx, stop := context.WithCancel(ctx)
	drained := make(chan struct{})
	go func() {
		defer close(drained)
		for {
			select {
			case <-drainCtx.Done():
				return
			case <-events:
			}
		}
	}()
	out, err := s.Run(ctx, driver.Input{Message: "Local connector capability check. Do not use tools or access files. Reply exactly READY."}, events)
	stop()
	<-drained
	if err != nil {
		return info, err
	}
	if out.Cancelled || strings.TrimSpace(out.Text) != "READY" {
		return info, protocol.Fail("UNAVAILABLE", "runtime access check did not complete; the onboarding code was not consumed")
	}
	return info, nil
}

// Runtimes without a tested restricted setting support only full; the prompt still forbids tools.
// A runtime that has a restricted setting but failed to apply it, such as a permission policy the
// OpenClaw Gateway rejected, fails the check instead: full mode would run the model unrestricted.
func openPreflightSession(ctx context.Context, d driver.Driver) (driver.Session, error) {
	s, err := d.OpenSession(ctx, "connect-preflight", "restricted")
	if errors.Is(err, driver.ErrModeUnsupported) {
		return d.OpenSession(ctx, "connect-preflight", "full")
	}
	return s, err
}
