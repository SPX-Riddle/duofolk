package native

import (
	"context"
	"errors"
	"sync/atomic"

	"github.com/SPX-Riddle/duofolk/connector/internal/process"
)

// flight is one shared step, such as starting a runtime or opening the session of a context key,
// that several turns may wait for. The step runs once outside the driver lock; every waiter stops
// waiting at its own deadline without ending the step for the others.
type flight[T any] struct {
	done  chan struct{}
	value T
	err   error
	// expired is set when the step failed after its own context ended. The step may have turned
	// that into another error, such as a login check whose command was killed reporting "not
	// logged in"; the error says nothing about the runtime then.
	expired bool
	// waiters counts the calls that waited for the step, so a test can tell that a turn joined it.
	waiters atomic.Int32
}

func newFlight[T any]() *flight[T] { return &flight[T]{done: make(chan struct{})} }

// finish records the result of the step that ran under ctx. A Stop ends the step for good and is
// kept as it is, even when the step's context expired too: no waiter may retry it in the next
// lifecycle. Any other failure after the step's own context ended counts as expired.
func (f *flight[T]) finish(ctx context.Context, value T, err error) {
	f.value, f.err = value, err
	if err != nil && !errors.Is(err, errStopped) && ctx.Err() != nil {
		f.expired = true
		f.err = ctx.Err()
	}
	close(f.done)
}

// wait returns the result of the step, or the waiter's own context error. retry is true when the
// step failed only because the context it ran under ended while this waiter's has not, so the
// waiter should run the step again under its own deadline. A waiter whose own context ended
// never retries, so the retries end with the last deadline.
func (f *flight[T]) wait(ctx context.Context) (value T, retry bool, err error) {
	f.waiters.Add(1)
	select {
	case <-f.done:
		if f.expired && ctx.Err() == nil {
			return value, true, f.err
		}
		if ctx.Err() != nil {
			return value, false, ctx.Err()
		}
		return f.value, false, f.err
	case <-ctx.Done():
		return value, false, ctx.Err()
	}
}

// errDiscarded ends an open whose key was discarded while it ran. Its session is not used; a turn
// waiting for it opens the key again.
var errDiscarded = errors.New("the session was discarded while it opened")

// errStopped ends an open or a start that the driver's Stop overtook. Its session or process
// belongs to the stopped runtime and is never handed out.
var errStopped = errors.New("the runtime was stopped while the session opened")

// lifecycleOf pins the driver lifecycle a turn's call began in. The first look records it; a later
// look, when the call retries after a shared step, reports errStopped once a Stop ended that
// lifecycle, so the call never continues in the next one. The caller holds the driver lock.
func lifecycleOf(pinned *int, current int) error {
	if *pinned < 0 {
		*pinned = current
		return nil
	}
	if *pinned != current {
		return errStopped
	}
	return nil
}

// detach keeps the deadline of ctx but not its cancellation: a shared step started for one turn
// goes on when that turn is stopped, so the other turns waiting for it are not affected.
func detach(ctx context.Context) (context.Context, context.CancelFunc) {
	base := context.WithoutCancel(ctx)
	if deadline, ok := ctx.Deadline(); ok {
		return context.WithDeadline(base, deadline)
	}
	return context.WithCancel(base)
}

// closeAll closes runtime processes after the driver lock is released: Close waits for the exit.
func closeAll(processes []*process.Process) {
	for _, p := range processes {
		_ = p.Close()
	}
}

func exited(p *process.Process) bool {
	select {
	case <-p.Done:
		return true
	default:
		return false
	}
}
