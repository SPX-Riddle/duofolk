//go:build !duofolk_fake

package runtime

import (
	"fmt"

	"github.com/SPX-Riddle/duofolk/connector/internal/driver"
	"github.com/SPX-Riddle/duofolk/connector/internal/driver/native"
)

func fakeDriver(native.Options) (driver.Driver, error) {
	return nil, fmt.Errorf("fake driver is unavailable in production builds")
}
