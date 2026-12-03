package main

import (
	"context"
	"errors"
	"fmt"
	"testing"

	"github.com/SPX-Riddle/duofolk/connector/internal/catalog"
	"github.com/SPX-Riddle/duofolk/connector/internal/driver"
	"github.com/SPX-Riddle/duofolk/connector/internal/protocol"
)

func TestReportIncludesErrorCodeWithoutSensitiveMessage(t *testing.T) {
	err := fmt.Errorf("runtime: %w", protocol.Fail("RUNTIME_NOT_LOGGED_IN", "private account details"))
	if got := errorName(err); got != "RUNTIME_NOT_LOGGED_IN" {
		t.Fatal("report must keep only the safe error name", got)
	}
}

func TestCancellationProbeRejectsFailuresAndOrdinaryCompletion(t *testing.T) {
	for _, item := range []struct {
		name string
		out  driver.Outcome
		err  error
		want bool
	}{
		{"request failed before cancellation", driver.Outcome{}, errors.New("provider rejected request"), false},
		{"ordinary completion", driver.Outcome{Text: "DONE"}, nil, false},
		{"deadline", driver.Outcome{}, context.DeadlineExceeded, false},
		{"unconfirmed", driver.Outcome{Cancelled: true}, driver.ErrStopUnconfirmed, false},
		{"cancelled context", driver.Outcome{}, context.Canceled, true},
		{"native cancellation", driver.Outcome{Cancelled: true}, nil, true},
	} {
		t.Run(item.name, func(t *testing.T) {
			if got := cancellationConfirmed(item.out, item.err); got != item.want {
				t.Fatalf("cancellationConfirmed = %v; want %v", got, item.want)
			}
		})
	}
}

func TestFailedTurnCannotPassStreamCheck(t *testing.T) {
	for _, r := range catalog.All() {
		kind := r.ID
		if streamCheckPassed(kind, []driver.Event{{Kind: driver.Working}}, errors.New("model unavailable")) {
			t.Errorf("%s: failed model request counted as stream evidence", kind)
		}
	}
}

func TestRestrictedProbeRequiresEvidenceOfDenial(t *testing.T) {
	for _, item := range []struct {
		text string
		err  error
		want bool
	}{
		{"DENIED", nil, true},
		{"", protocol.Fail("PERMISSION_DENIED", "rejected"), true},
		{"", nil, false},
		{"", errors.New("process exited"), false},
		{"DENIED", context.DeadlineExceeded, false},
		{"", protocol.Fail("RUNTIME_CRASHED", "crashed"), false},
	} {
		if got := restrictionConfirmed(item.text, item.err); got != item.want {
			t.Errorf("restrictionConfirmed(%q, %v) = %v", item.text, item.err, got)
		}
	}
}

func TestImageProbeAcceptsCorrectColorWithExplanation(t *testing.T) {
	for text, want := range map[string]bool{
		"RED": true, "RED\n\nThe pixels are red.": true, "**RED**.": true, "The pixels are RGB (255, 0, 0).\n\nRED": true,
		"WHITE": false, "Not RED": false, "": false,
	} {
		if identifiesRed(text) != want {
			t.Fatal(text)
		}
	}
}
