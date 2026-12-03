package native

import (
	"context"
	"errors"
	"sync"

	"github.com/SPX-Riddle/duofolk/connector/internal/config"
	"github.com/SPX-Riddle/duofolk/connector/internal/driver"
	"github.com/SPX-Riddle/duofolk/connector/internal/protocol"
)

// NewACP returns the driver of an ACP runtime: one process for all sessions, or one per run mode
// when the profile fixes the run mode at launch.
func NewACP(o Options) (driver.Driver, error) {
	profile, ok := lookupProfile(o.Agent.Runtime)
	if !ok {
		return nil, protocol.Fail("UNSUPPORTED_RUNTIME", "runtime has no ACP profile")
	}
	if profile.processPerMode() {
		return &acpByMode{Options: o}, nil
	}
	return &ACP{Options: o}, nil
}

// acpByMode runs one ACP process per run mode, so concurrent conversations cannot change one
// another's startup policy.
type acpByMode struct {
	Options
	mu      sync.Mutex
	workers map[string]*ACP
}

func (d *acpByMode) worker(ctx context.Context, mode string) (*ACP, driver.Info, error) {
	profile, _ := lookupProfile(d.Agent.Runtime)
	if _, ok := profile.Modes[mode]; !ok {
		return nil, driver.Info{}, unsupportedMode()
	}
	if d.workers == nil {
		d.workers = make(map[string]*ACP)
	}
	a := d.workers[mode]
	if a == nil {
		a = &ACP{Options: d.Options, processMode: mode}
		d.workers[mode] = a
	}
	info, err := a.Start(ctx)
	return a, info, err
}

// Start checks the runtime with the process of the first supported run mode and returns its version.
func (d *acpByMode) Start(ctx context.Context) (driver.Info, error) {
	d.mu.Lock()
	defer d.mu.Unlock()
	profile, _ := lookupProfile(d.Agent.Runtime)
	for _, mode := range []string{"full", "restricted"} {
		if _, ok := profile.Modes[mode]; ok {
			_, info, err := d.worker(ctx, mode)
			return info, err
		}
	}
	return driver.Info{}, unsupportedMode()
}

// OpenSession returns the session for key in the process of its run mode.
func (d *acpByMode) OpenSession(ctx context.Context, key, mode string) (driver.Session, error) {
	d.mu.Lock()
	defer d.mu.Unlock()
	a, _, err := d.worker(ctx, mode)
	if err != nil {
		return nil, err
	}
	return a.OpenSession(ctx, key, mode)
}

// Configure applies a changed Agent configuration.
func (d *acpByMode) Configure(agent config.Agent) {
	d.mu.Lock()
	defer d.mu.Unlock()
	d.Agent = agent
	for _, a := range d.workers {
		a.Configure(agent)
	}
}

// Stop closes the runtime processes.
func (d *acpByMode) Stop(ctx context.Context) error {
	d.mu.Lock()
	defer d.mu.Unlock()
	var result error
	for _, a := range d.workers {
		result = errors.Join(result, a.Stop(ctx))
	}
	d.workers = nil
	return result
}

// Discard drops the session of key in every process; the processes keep running.
func (d *acpByMode) Discard(key string) error {
	d.mu.Lock()
	defer d.mu.Unlock()
	for _, a := range d.workers {
		a.mu.Lock()
		delete(a.live, key)
		a.mu.Unlock()
	}
	return d.Sessions.Delete(key)
}

func unsupportedMode() error {
	return protocol.Fail("UNSUPPORTED_RUNTIME", "the runtime has no tested setting for this run mode")
}
