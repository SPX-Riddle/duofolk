package native

import (
	"context"
	"errors"
	"sort"
	"strings"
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
// another's startup policy. mu guards only the worker table; every call into a worker runs
// outside it, so a worker that is starting holds up neither the other mode nor Discard.
type acpByMode struct {
	Options
	mu      sync.Mutex
	workers map[string]*ACP
}

func (d *acpByMode) worker(mode string) (*ACP, error) {
	d.mu.Lock()
	defer d.mu.Unlock()
	profile, _ := lookupProfile(d.Agent.Runtime)
	if _, ok := profile.Modes[mode]; !ok {
		return nil, unsupportedMode()
	}
	if d.workers == nil {
		d.workers = make(map[string]*ACP)
	}
	a := d.workers[mode]
	if a == nil {
		a = &ACP{Options: d.Options, processMode: mode}
		d.workers[mode] = a
	}
	return a, nil
}

func (d *acpByMode) all() []*ACP {
	d.mu.Lock()
	defer d.mu.Unlock()
	list := make([]*ACP, 0, len(d.workers))
	for _, a := range d.workers {
		list = append(list, a)
	}
	return list
}

// Start checks the runtime with the process of the first supported run mode and returns its version.
func (d *acpByMode) Start(ctx context.Context) (driver.Info, error) {
	d.mu.Lock()
	profile, _ := lookupProfile(d.Agent.Runtime)
	d.mu.Unlock()
	for _, mode := range []string{"full", "restricted"} {
		if _, ok := profile.Modes[mode]; ok {
			a, err := d.worker(mode)
			if err != nil {
				return driver.Info{}, err
			}
			return a.Start(ctx)
		}
	}
	return driver.Info{}, unsupportedMode()
}

// OpenSession returns the session for key in the process of its run mode.
func (d *acpByMode) OpenSession(ctx context.Context, key, mode string) (driver.Session, error) {
	a, err := d.worker(mode)
	if err != nil {
		return nil, err
	}
	if _, err = a.Start(ctx); err != nil {
		return nil, err
	}
	return a.OpenSession(ctx, key, mode)
}

// RuntimeDetail joins the non-fatal degradations of the workers.
func (d *acpByMode) RuntimeDetail() string {
	details := []string{}
	for _, a := range d.all() {
		if detail := a.RuntimeDetail(); detail != "" {
			details = append(details, detail)
		}
	}
	sort.Strings(details)
	return strings.Join(details, "; ")
}

// Configure applies a changed Agent configuration.
func (d *acpByMode) Configure(agent config.Agent) {
	d.mu.Lock()
	d.Agent = agent
	d.mu.Unlock()
	for _, a := range d.all() {
		a.Configure(agent)
	}
}

// Stop closes the runtime processes.
func (d *acpByMode) Stop(ctx context.Context) error {
	d.mu.Lock()
	workers := d.workers
	d.workers = nil
	d.mu.Unlock()
	var result error
	for _, a := range workers {
		result = errors.Join(result, a.Stop(ctx))
	}
	return result
}

// Discard drops the session of key in every process; the processes keep running.
func (d *acpByMode) Discard(key string) error {
	for _, a := range d.all() {
		a.drop(key)
	}
	return d.Sessions.Delete(key)
}

func unsupportedMode() error {
	return errors.Join(
		protocol.Fail("UNSUPPORTED_RUNTIME", "the runtime has no tested setting for this run mode"),
		driver.ErrModeUnsupported,
	)
}
