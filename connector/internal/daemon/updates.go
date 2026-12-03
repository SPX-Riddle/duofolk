package daemon

import (
	"context"
	"math/rand/v2"
	"time"

	"github.com/SPX-Riddle/duofolk/connector/internal/config"
	"github.com/SPX-Riddle/duofolk/connector/internal/control"
)

func (d *Daemon) requestUpdate(force bool) {
	if d.updateChecks == nil {
		return
	}
	select {
	case d.updateChecks <- force:
	default:
	}
}
func (d *Daemon) updates(ctx context.Context) {
	defer d.wg.Done()
	next := time.NewTimer(6*time.Hour + time.Duration(rand.IntN(1801))*time.Second)
	defer next.Stop()
	idle := time.NewTicker(time.Minute)
	defer idle.Stop()
	state := updateState{}
	for {
		check, force := false, false
		select {
		case <-ctx.Done():
			return
		case request := <-d.updateChecks:
			force = request
			check = true
		case <-next.C:
			check = true
			next.Reset(6*time.Hour + time.Duration(rand.IntN(1801))*time.Second)
		case <-idle.C:
		}
		d.checkUpdate(ctx, &state, check, force)
	}
}

type updateState struct{ pending, forced bool }

func (d *Daemon) checkUpdate(ctx context.Context, state *updateState, check, force bool) {
	c, err := config.Load(d.Home)
	if err != nil {
		return
	}
	if !c.AutoUpdate {
		*state = updateState{}
		return
	}
	state.forced = state.forced || force
	if check && d.StageUpdate != nil {
		probe, cancel := context.WithTimeout(ctx, 5*time.Minute)
		ready, err := d.StageUpdate(probe)
		cancel()
		if err != nil {
			d.logger.Warn("automatic update check failed")
		} else {
			state.pending = ready
		}
	}
	if !state.pending || d.Action == nil {
		return
	}
	d.mu.Lock()
	ready := state.forced
	if !state.forced {
		ready = true
		for _, u := range d.units {
			u.mu.Lock()
			e := u.engine
			u.mu.Unlock()
			if e != nil && !e.IdleFor(10*time.Minute) {
				ready = false
				break
			}
		}
	}
	busy := d.scheduling
	if ready && !busy {
		d.scheduling = true
	}
	d.mu.Unlock()
	if !ready || busy {
		return
	}
	if err = d.Action(ctx, control.Request{Action: "update"}); err != nil && ctx.Err() == nil {
		d.logger.Error("automatic update scheduling failed")
	} else if err == nil {
		*state = updateState{}
	}
	d.mu.Lock()
	d.scheduling = false
	d.mu.Unlock()
}
