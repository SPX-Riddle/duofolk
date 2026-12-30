// Package driver defines what the engine needs from an Agent runtime.
package driver

import (
	"context"
	"errors"
)

// EventKind tells what an Event reports.
type EventKind string

// The kinds of Event.
const (
	Reasoning EventKind = "reasoning"
	Text      EventKind = "text"
	Tool      EventKind = "tool"
	Working   EventKind = "working"
)

// ToolPhase marks the start or the end of a running tool so the idle timeout can pause while it
// runs. A Tool event without a phase is plain activity.
type ToolPhase string

// The phases of a tool.
const (
	ToolStart ToolPhase = "start"
	ToolEnd   ToolPhase = "end"
)

// Event is a piece of activity from a running turn.
type Event struct {
	Kind    EventKind
	Text    string
	Replace bool
	Phase   ToolPhase
}

// Info describes a started runtime.
type Info struct {
	Version  string
	Model    string
	LoggedIn bool
}

// Input is what a session receives for one turn. The message is complete on its own: the platform puts
// the rules into it, so a session sends it as an ordinary user message and adds no instructions.
type Input struct {
	Message string
	// MessageWithHistory, when not empty, is the message with the conversation's recent history. A
	// session sends it instead of Message when the turn is the first input of a newly created native
	// session, so a session the runtime could not restore does not lose the conversation.
	MessageWithHistory string
	Images             []string
	Workdir            string
}

// Text is the message to send: the form with history for the first input of a new native session.
func (i Input) Text(newSession bool) string {
	if newSession && i.MessageWithHistory != "" {
		return i.MessageWithHistory
	}
	return i.Message
}

// Outcome is what a session returns for one turn.
type Outcome struct {
	Text      string
	Model     string
	Cancelled bool
}

// Driver starts a runtime and opens sessions in it.
//
// Two rules keep a turn cheap; the engine calls Start before every turn and OpenSession for
// each turn of the same context:
//
//   - Start does real work (version probe, login check, process launch) only the first time,
//     after a failed Start or after Configure changed the Agent. Otherwise it returns the
//     cached Info at once. A failed Start must not leave a cached Info behind.
//     Configure never cuts off a running turn: a process that belongs to the old
//     configuration is replaced by the first Start that finds no turn running in it.
//   - OpenSession reuses the live session of a key in memory. It rebuilds the session only
//     when the runtime process exited, the permission mode changed, or no session exists yet.
//   - Discard drops the native session of a key whose turn did not confirm its stop, so the
//     next OpenSession for that key starts a new one. A runtime process that other sessions
//     share keeps running; a process that holds only this session is closed.
type Driver interface {
	Start(context.Context) (Info, error)
	OpenSession(ctx context.Context, key, mode string) (Session, error)
	Discard(string) error
	Stop(context.Context) error
}

// ErrModeUnsupported marks an OpenSession failure because the runtime has no tested setting for
// the run mode at all. A setting or policy that failed to apply is a different failure: it does
// not carry this error, so a caller never falls back to a wider mode because of it.
var ErrModeUnsupported = errors.New("run mode unsupported by the runtime")

// Detailer exposes a non-fatal runtime degradation that should be shown in
// runtimeStatus while the driver remains usable.
type Detailer interface {
	RuntimeDetail() string
}

// Session runs the turns of one context in the runtime.
type Session interface {
	Run(context.Context, Input, chan<- Event) (Outcome, error)
	Cancel(context.Context) error
}
