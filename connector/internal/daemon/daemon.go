// Package daemon owns independent agent runtimes and their local control endpoint.
package daemon

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"log/slog"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"

	"github.com/SPX-Riddle/duofolk/connector/internal/attach"
	"github.com/SPX-Riddle/duofolk/connector/internal/buildinfo"
	"github.com/SPX-Riddle/duofolk/connector/internal/channel"
	"github.com/SPX-Riddle/duofolk/connector/internal/config"
	"github.com/SPX-Riddle/duofolk/connector/internal/control"
	"github.com/SPX-Riddle/duofolk/connector/internal/driver/native"
	"github.com/SPX-Riddle/duofolk/connector/internal/engine"
	"github.com/SPX-Riddle/duofolk/connector/internal/logx"
	"github.com/SPX-Riddle/duofolk/connector/internal/protocol"
	runtimes "github.com/SPX-Riddle/duofolk/connector/internal/runtime"
	"github.com/SPX-Riddle/duofolk/connector/internal/skill"
	"github.com/SPX-Riddle/duofolk/connector/internal/store"
)

// AgentStatus is the state of one Agent as shown by the status command.
type AgentStatus struct {
	Agent   config.Agent           `json:"agent"`
	Online  bool                   `json:"online"`
	State   string                 `json:"state"`
	Detail  string                 `json:"detail,omitempty"`
	Runtime protocol.RuntimeStatus `json:"runtime"`
	Turns   map[string]any         `json:"turns,omitempty"`
}

// Status is the state of the service and its Agents.
type Status struct {
	State       string        `json:"state"`
	Version     string        `json:"version"`
	Development bool          `json:"development"`
	Agents      []AgentStatus `json:"agents"`
}

// Action performs a scheduled service action (update, stop, restart, agent removal or uninstall)
// once the Agents involved are idle.
type Action func(context.Context, control.Request) error

// Daemon is the connector service: it runs one connection per Agent and answers control requests.
type Daemon struct {
	StageUpdate  func(context.Context) (bool, error)
	updateChecks chan bool
	Home         string
	Action       Action
	ctx          context.Context
	mu           sync.Mutex
	units        map[string]*unit
	logger       *slog.Logger
	wg           sync.WaitGroup
	scheduling   bool
}
type unit struct {
	mu            sync.Mutex
	agent         config.Agent
	cancel        context.CancelFunc
	done          chan struct{}
	channel       *channel.Client
	engine        *engine.Engine
	state, detail string
	runtime       protocol.RuntimeStatus
	welcome       func(protocol.Welcome)
}

// Run serves until ctx ends.
func (d *Daemon) Run(ctx context.Context) error {
	listener, err := control.Listen(d.Home)
	if err != nil {
		return err
	}
	defer func() { _ = listener.Close() }()
	ctx, cancel := context.WithCancel(ctx)
	defer cancel()
	d.ctx = ctx
	d.updateChecks = make(chan bool, 8)
	d.units = map[string]*unit{}
	writer := &logx.Writer{Directory: filepath.Join(d.Home, "logs"), Prefix: "duofolk-"}
	d.logger = logx.New(writer)
	d.clean("service logs", writer.Clean)
	stopped, err := d.recordStart(time.Now())
	if err != nil {
		return err
	}
	if stopped {
		return nil
	}
	defer func() {
		cancel()
		d.mu.Lock()
		units := make([]*unit, 0, len(d.units))
		for _, u := range d.units {
			units = append(units, u)
		}
		d.mu.Unlock()
		for _, u := range units {
			u.cancel()
		}
		d.wg.Wait()
	}()
	go func() {
		timer := time.NewTimer(5 * time.Minute)
		defer timer.Stop()
		select {
		case <-ctx.Done():
		case <-timer.C:
			d.writeRun("crashes.json", []byte("[]"))
		}
	}()
	d.wg.Add(1)
	go d.updates(ctx)
	if err = d.Reload(); err != nil {
		return err
	}
	d.logger.Info("service started", "version", buildinfo.Version)
	err = control.ServeListener(ctx, listener, d.handle)
	d.logger.Info("service stopped")
	if err == nil {
		d.writeRun("crashes.json", []byte("[]"))
	}
	return err
}

// writeRun saves a run-state file. A failed write only costs the state, so it is logged and the service keeps running.
func (d *Daemon) writeRun(name string, data []byte) {
	if err := store.AtomicWrite(filepath.Join(d.Home, "run", name), data, 0600); err != nil {
		d.logger.Warn("write run state failed", "file", name, "error", err)
	}
}

func (d *Daemon) removeRun(name string) {
	if err := os.Remove(filepath.Join(d.Home, "run", name)); err != nil && !os.IsNotExist(err) {
		d.logger.Warn("remove run state failed", "file", name, "error", err)
	}
}

// clean removes expired files. Leftovers are retried at the next start.
func (d *Daemon) clean(what string, clean func(time.Time) error) {
	if err := clean(time.Now()); err != nil {
		d.logger.Warn("clean expired files failed", "files", what, "error", err)
	}
}

// Reload applies the configured Agents: it starts those without a running unit, passes changed
// settings to running ones and stops the units of removed Agents.
func (d *Daemon) Reload() error {
	c, err := config.Load(d.Home)
	if err != nil {
		return err
	}
	agents, err := config.Agents(d.Home)
	if err != nil {
		return err
	}
	d.mu.Lock()
	defer d.mu.Unlock()
	seen := map[string]bool{}
	for _, a := range agents {
		seen[a.ID] = true
		if existing := d.units[a.ID]; existing != nil {
			existing.mu.Lock()
			same := existing.agent == a
			existing.mu.Unlock()
			select {
			case <-existing.done:
				same = false
				delete(d.units, a.ID)
			default:
			}
			if same {
				continue
			}
			select {
			case <-existing.done:
			default:
				existing.mu.Lock()
				existing.agent = a
				e := existing.engine
				existing.mu.Unlock()
				if e != nil {
					e.Configure(a)
				}
				continue
			}
		}
		ctx, cancel := context.WithCancel(d.ctx)
		u := &unit{agent: a, cancel: cancel, done: make(chan struct{}), state: "starting"}
		d.units[a.ID] = u
		d.wg.Add(1)
		go func() { defer d.wg.Done(); defer close(u.done); d.runUnit(ctx, c, u) }()
	}
	for id, u := range d.units {
		if !seen[id] {
			u.cancel()
			delete(d.units, id)
		}
	}
	return nil
}
func (d *Daemon) runUnit(ctx context.Context, c config.Config, u *unit) {
	u.mu.Lock()
	a := u.agent
	u.mu.Unlock()
	defer func() {
		if recover() != nil {
			u.setState("crashed", "agent runtime panicked")
			d.logger.Error("agent runtime panicked", "agentId", a.ID)
		}
	}()
	dir, _ := config.AgentDir(d.Home, a.ID)
	token, err := config.Credential(d.Home, a.ID)
	if err != nil {
		u.setState("notReady", "local credential unavailable")
		return
	}
	if a.Executable == "" {
		u.setState("notReady", "runtime CLI not found in the service PATH or its recorded directory")
		return
	}
	sessions, err := store.OpenSessions(filepath.Join(dir, "sessions.json"))
	if err != nil {
		u.setState("notReady", "invalid local session mapping")
		return
	}
	stderr := &logx.Writer{Directory: filepath.Join(d.Home, "logs", "agents"), Prefix: a.ID + "-", Secrets: []string{token}}
	d.clean("agent logs", stderr.Clean)
	driver, err := runtimes.New(
		native.Options{Agent: a, Environment: config.Environment(c, a, token), Sessions: sessions, DataDir: dir, Stderr: stderr, Logger: d.logger.With("agentId", a.ID)},
	)
	if err != nil {
		u.setState("notReady", err.Error())
		return
	}
	// Best-effort shutdown; the process is exiting.
	defer func() { _ = driver.Stop(context.Background()) }()
	client := channel.New(channel.API{BaseURL: c.BaseURL, Token: token}, a.Runtime, "")
	client.Upgrade = func() { d.requestUpdate(true) }
	client.Metadata = func(info *protocol.ClientInfo) {
		// Read on every connection: the setting and the skill may change while the service runs.
		if current, err := config.Load(d.Home); err == nil {
			autoUpdate := current.AutoUpdate
			info.AutoUpdate = &autoUpdate
		}
		info.Skill = skill.Installed(a.SkillDir)
	}
	u.welcome = func(w protocol.Welcome) {
		if !w.Time.ServerTime.IsZero() {
			stamp, err := json.Marshal(
				map[string]any{"observedAt": protocol.UTC(time.Now()), "skewSeconds": time.Since(w.Time.ServerTime.Time).Seconds()},
			)
			if err == nil {
				d.writeRun("clock.json", stamp)
			}
		}
		if native.Compare(w.Connector.LatestVersion, buildinfo.Version) > 0 {
			d.requestUpdate(false)
		}
	}
	files := &attach.Transfer{Root: filepath.Join(dir, "inbox"), Secure: strings.HasPrefix(c.BaseURL, "https:"), API: client.API}
	d.clean("attachment inbox", files.Clean)
	e := engine.New(
		ctx,
		driver,
		client,
		files,
		engine.Options{
			Agent:   a,
			Runtime: func(status protocol.RuntimeStatus) { u.mu.Lock(); u.runtime = status; u.mu.Unlock() },
			Logger:  d.logger,
		},
	)
	defer e.Close()
	u.mu.Lock()
	u.channel = client
	u.engine = e
	u.mu.Unlock()
	client.Handler = u
	defer func() { _ = client.Close() }()
	probe, stop := context.WithTimeout(ctx, 30*time.Second)
	info, err := driver.Start(probe)
	stop()
	client.RuntimeVersion = info.Version
	e.Runtime(info, err)
	if err != nil {
		u.setState("notReady", "runtime startup failed")
	} else {
		u.setState("ready", "")
		u.mu.Lock()
		u.runtime = protocol.RuntimeStatus{Kind: a.Runtime, Version: info.Version, Model: info.Model, RunMode: "full", State: "ready"}
		u.mu.Unlock()
	}
	if err = client.Run(ctx); err != nil && ctx.Err() == nil {
		d.logger.Warn("agent connection stopped", "agentId", a.ID)
	}
}
func (u *unit) setState(state, detail string) {
	u.mu.Lock()
	defer u.mu.Unlock()
	u.state = state
	u.detail = detail
}
func (u *unit) Receive(f protocol.Frame) error { return u.engine.Receive(f) }
func (u *unit) Welcome(w protocol.Welcome) {
	u.engine.Welcome(w)
	u.mu.Lock()
	status := u.runtime
	u.mu.Unlock()
	if status.State != "" {
		_ = protocol.Send(u.channel, "runtimeStatus", "", status)
	}
	if u.welcome != nil {
		u.welcome(w)
	}
}
func (u *unit) Reconnect()                      { u.engine.Reconnect() }
func (u *unit) ActiveTurns() []protocol.Locator { return u.engine.ActiveTurns() }
func (u *unit) Disconnected(reason string) {
	u.engine.Disconnected(reason)
	if reason != "disconnected" {
		u.setState(reason, "")
	}
}

// Status returns the state of the service and its Agents.
func (d *Daemon) Status() Status {
	d.mu.Lock()
	units := make([]*unit, 0, len(d.units))
	for _, u := range d.units {
		units = append(units, u)
	}
	d.mu.Unlock()
	status := Status{State: "running", Version: buildinfo.Version, Development: buildinfo.Development == "true", Agents: []AgentStatus{}}
	for _, u := range units {
		u.mu.Lock()
		s := AgentStatus{Agent: u.agent, State: u.state, Detail: u.detail, Runtime: u.runtime}
		client, e := u.channel, u.engine
		u.mu.Unlock()
		if client != nil {
			s.Online = client.Online()
		}
		if e != nil {
			s.Turns = e.Status()
		}
		status.Agents = append(status.Agents, s)
	}
	return status
}
func (d *Daemon) handle(ctx context.Context, r control.Request) (any, error) {
	switch r.Action {
	case "status":
		return d.Status(), nil
	case "reload":
		return "reloaded", d.Reload()
	case "stop-agent":
		d.mu.Lock()
		u := d.units[r.AgentID]
		delete(d.units, r.AgentID)
		d.mu.Unlock()
		if u != nil {
			u.cancel()
			select {
			case <-u.done:
			case <-ctx.Done():
				return nil, ctx.Err()
			}
		}
		return "stopped", nil
	case "schedule":
		if d.Action == nil {
			return nil, errors.New("service actions are unavailable")
		}
		var action control.Request
		if err := json.Unmarshal(r.Payload, &action); err != nil {
			return nil, err
		}
		switch action.Action {
		case "update", "service-stop", "service-restart", "agent-remove", "uninstall":
		default:
			return nil, errors.New("unsupported scheduled action")
		}
		d.mu.Lock()
		if d.scheduling {
			d.mu.Unlock()
			return nil, errors.New("another service action is scheduled")
		}
		d.scheduling = true
		d.mu.Unlock()
		go d.schedule(r.AgentID, action)
		return map[string]string{"state": "scheduled", "agentId": r.AgentID}, nil
	default:
		return nil, fmt.Errorf("unknown control action %q", r.Action)
	}
}
func (d *Daemon) schedule(agentID string, r control.Request) {
	defer func() { d.mu.Lock(); d.scheduling = false; d.mu.Unlock() }()
	deadline := time.NewTimer(2 * time.Minute)
	defer deadline.Stop()
	ticker := time.NewTicker(100 * time.Millisecond)
	defer ticker.Stop()
	for {
		ready := true
		d.mu.Lock()
		for id, u := range d.units {
			if agentID != "" && id != agentID {
				continue
			}
			u.mu.Lock()
			e := u.engine
			u.mu.Unlock()
			if e != nil && !e.Settled() {
				ready = false
			}
		}
		d.mu.Unlock()
		if ready {
			break
		}
		select {
		case <-d.ctx.Done():
			return
		case <-deadline.C:
			ready = true
		case <-ticker.C:
		}
		if ready {
			break
		}
	}
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Minute)
	defer cancel()
	if err := d.Action(ctx, r); err != nil {
		d.logger.Error("scheduled service action failed", "action", r.Action)
	}
}
func (d *Daemon) recordStart(now time.Time) (bool, error) {
	path := filepath.Join(d.Home, "run", "crashes.json")
	var starts []protocol.Timestamp
	b, err := os.ReadFile(path)
	if err != nil && !os.IsNotExist(err) {
		return false, err
	}
	if len(b) > 0 {
		if err = json.Unmarshal(b, &starts); err != nil {
			return false, err
		}
	}
	recent := []protocol.Timestamp{}
	for _, s := range starts {
		if now.Sub(s.Time) < 10*time.Minute {
			recent = append(recent, s)
		}
	}
	recent = append(recent, protocol.UTC(now))
	b, err = json.Marshal(recent)
	if err != nil {
		return false, err
	}
	if err = store.AtomicWrite(path, b, 0600); err != nil {
		return false, err
	}
	if len(recent) >= 5 {
		d.writeRun("stopped-reason", []byte("service stopped after repeated crashes"))
		return true, nil
	}
	d.removeRun("stopped-reason")
	return false, nil
}
