//go:build darwin || windows

package service

import (
	"encoding/xml"
	"strings"
)

// xmlText escapes s for the launchd and Task Scheduler XML definitions.
func xmlText(s string) string {
	var b strings.Builder
	_ = xml.EscapeText(&b, []byte(s))
	return b.String()
}
