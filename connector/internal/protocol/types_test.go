package protocol

import (
	"encoding/json"
	"os"
	"path/filepath"
	"testing"
	"time"
)

func TestAllAgentExamplesRoundTrip(t *testing.T) {
	paths, err := filepath.Glob("testdata/agent/*.json")
	if err != nil {
		t.Fatal(err)
	}
	if len(paths) < 12 {
		t.Fatal("agent fixtures not found")
	}
	for _, path := range paths {
		t.Run(filepath.Base(path), func(t *testing.T) {
			raw, err := os.ReadFile(path)
			if err != nil {
				t.Fatal(err)
			}
			var frame Frame
			if err = json.Unmarshal(raw, &frame); err != nil || frame.Type == "" || len(frame.Data) == 0 {
				t.Fatal(err)
			}
			encoded, err := json.Marshal(frame)
			if err != nil {
				t.Fatal(err)
			}
			var again Frame
			if json.Unmarshal(encoded, &again) != nil || again.Type != frame.Type || again.ID != frame.ID ||
				again.ReplyTo != frame.ReplyTo {
				t.Fatal("frame changed")
			}
		})
	}
}
func TestTimestampUsesUTCAndRejectsLocalOffsets(t *testing.T) {
	b, err := json.Marshal(UTC(time.Date(2026, 11, 3, 8, 0, 0, 0, time.FixedZone("offset", 8*3600))))
	if err != nil || string(b) != `"2026-11-03 00:00:00"` {
		t.Fatal(string(b), err)
	}
	var stamp Timestamp
	if json.Unmarshal([]byte(`"2026-11-03T08:00:00+08:00"`), &stamp) == nil {
		t.Fatal("unsupported wire timestamp accepted")
	}
}
func TestUnknownInternalErrorNeverUsesUnregisteredCode(t *testing.T) {
	e := Fail("TYPO", "failure")
	if e.Name != "INTERNAL" || e.Code != ErrorCodes["INTERNAL"] {
		t.Fatal(e)
	}
}
