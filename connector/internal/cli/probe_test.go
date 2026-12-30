package cli

import (
	"context"
	"errors"
	"slices"
	"strings"
	"testing"

	"github.com/SPX-Riddle/duofolk/connector/internal/catalog"
	"github.com/SPX-Riddle/duofolk/connector/internal/driver"
	"github.com/SPX-Riddle/duofolk/connector/internal/protocol"
)

type probeDriver struct {
	invoked bool
	mode    string
	err     error
	// modes lists the run modes with a tested setting; nil means every mode.
	modes   []string
	openErr error
	opened  []string
}

func (d *probeDriver) Start(context.Context) (driver.Info, error) {
	return driver.Info{LoggedIn: true}, nil
}
func (d *probeDriver) OpenSession(_ context.Context, _, mode string) (driver.Session, error) {
	d.opened = append(d.opened, mode)
	if d.openErr != nil {
		return nil, d.openErr
	}
	if d.modes != nil && !slices.Contains(d.modes, mode) {
		return nil, errors.Join(protocol.Fail("UNSUPPORTED_RUNTIME", "the runtime has no tested setting for this run mode"), driver.ErrModeUnsupported)
	}
	d.mode = mode
	return d, nil
}
func (d *probeDriver) Stop(context.Context) error   { return nil }
func (d *probeDriver) Discard(string) error         { return nil }
func (d *probeDriver) Cancel(context.Context) error { return nil }
func (d *probeDriver) Run(context.Context, driver.Input, chan<- driver.Event) (driver.Outcome, error) {
	d.invoked = true
	return driver.Outcome{Text: "READY"}, d.err
}

func TestACPPreflightDoesNotTreatInitializationAsAuthentication(t *testing.T) {
	for _, r := range catalog.All() {
		if !r.ACP {
			continue
		}
		kind := r.ID
		for _, failure := range []error{nil, errors.New("provider authentication required")} {
			d := &probeDriver{err: failure}
			_, err := probeRuntime(context.Background(), d, kind, true)
			if err != failure || !d.invoked || d.mode != "restricted" {
				t.Fatal(kind, err, d.invoked, d.mode)
			}
		}
	}
	d := &probeDriver{}
	if _, err := probeRuntime(context.Background(), d, "codex", true); err != nil || d.invoked {
		t.Fatal("runtime with a native authentication check should not run an extra turn", err)
	}
}

func TestPreflightUsesFullOnlyWhenRestrictedIsUnsupported(t *testing.T) {
	for _, kind := range []string{"goose", "hermes", "cursor"} {
		d := &probeDriver{modes: []string{"full"}}
		if _, err := probeRuntime(context.Background(), d, kind, true); err != nil || !d.invoked ||
			strings.Join(d.opened, ",") != "restricted,full" {
			t.Fatal(kind, err, d.invoked, d.opened)
		}
	}
	d := &probeDriver{modes: []string{"full", "restricted"}}
	if _, err := probeRuntime(context.Background(), d, "kimi", true); err != nil || strings.Join(d.opened, ",") != "restricted" {
		t.Fatal("a runtime with a restricted setting must be checked in restricted mode", err, d.opened)
	}
	d = &probeDriver{modes: []string{}}
	if _, err := probeRuntime(context.Background(), d, "goose", true); err == nil || d.invoked {
		t.Fatal("a runtime without any supported mode must fail", err)
	}
}

func TestPreflightKeepsOtherSessionErrors(t *testing.T) {
	for _, failure := range []error{
		protocol.Fail("RUNTIME_NOT_LOGGED_IN", "log in"),
		errors.New("ACP runtime is not started"),
		// A restricted setting that exists but failed to apply is not a missing mode.
		protocol.Fail("UNSUPPORTED_RUNTIME", "the permission policy could not be applied"),
	} {
		d := &probeDriver{openErr: failure}
		if _, err := probeRuntime(context.Background(), d, "kimi", true); err != failure || d.invoked ||
			strings.Join(d.opened, ",") != "restricted" {
			t.Fatal(err, d.invoked, d.opened)
		}
	}
}
