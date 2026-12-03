// Package runtime chooses the driver for an Agent runtime.
package runtime

import (
	"fmt"

	"github.com/SPX-Riddle/duofolk/connector/internal/catalog"
	"github.com/SPX-Riddle/duofolk/connector/internal/driver"
	"github.com/SPX-Riddle/duofolk/connector/internal/driver/native"
)

// New returns the driver for the Agent runtime in o.
func New(o native.Options) (driver.Driver, error) {
	if o.Agent.Driver == "fake" {
		return fakeDriver(o)
	}
	if o.Agent.Driver != "" && o.Agent.Driver != "native" {
		return nil, fmt.Errorf("unsupported driver")
	}
	if r, ok := catalog.Lookup(o.Agent.Runtime); ok && r.ACP {
		return native.NewACP(o)
	}
	switch o.Agent.Runtime {
	case "codex":
		return &native.Codex{Options: o}, nil
	case "claude":
		return &native.Claude{Options: o}, nil
	case "pi":
		return &native.Pi{Options: o}, nil
	}
	return nil, fmt.Errorf("unsupported runtime")
}
