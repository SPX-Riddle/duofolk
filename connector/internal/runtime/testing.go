//go:build duofolk_fake

package runtime

import (
	"github.com/SPX-Riddle/duofolk/connector/internal/driver"
	"github.com/SPX-Riddle/duofolk/connector/internal/driver/fake"
	"github.com/SPX-Riddle/duofolk/connector/internal/driver/native"
)

func fakeDriver(o native.Options) (driver.Driver, error) {
	return &fake.Driver{Root: o.DataDir}, nil
}
