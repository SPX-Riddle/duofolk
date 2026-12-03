package driver

import "errors"

// ErrStopUnconfirmed means the native runtime did not acknowledge cancellation.
// A disconnected bridge is not evidence that its remote tools stopped.
var ErrStopUnconfirmed = errors.New("runtime stop was not confirmed")

// ErrOpenClawGateway marks an OpenClaw failure that usually means its Gateway is not running.
var ErrOpenClawGateway = errors.New("OpenClaw Gateway may be unavailable")
