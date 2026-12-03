package result

import (
	"strings"
	"testing"
	"unicode/utf8"

	"github.com/SPX-Riddle/duofolk/connector/internal/protocol"
)

// The incremental filter must produce exactly what the full rescan produces, line by line,
// while touching only the text of each event.
func TestStreamFilterMatchesFullRescanAndTouchesOnlyNewText(t *testing.T) {
	events := []string{
		"first line\nATT", "ACH: /secret/path\nsec", "ond line\n",
		"NO_REPLY\n", "kept\n", "日本語😀 text\npartial",
	}
	var f StreamFilter
	for i, event := range events {
		f.Add(event)
		want := StreamReply(strings.Join(events[:i+1], ""))
		if got := f.Text(); got != want {
			t.Fatalf("event %d: got %q want %q", i, got, want)
		}
	}
	f.Add("\n") // the final newline turns the partial line into a complete one
	if got, want := f.Text(), StreamReply(strings.Join(events, "")+"\n"); got != want {
		t.Fatalf("final: got %q want %q", got, want)
	}
}

// A long reply streamed in many small events must cost work proportional to the new text,
// not to the whole reply: the filter may not rescan what it already emitted.
func TestStreamFilterWorkIsProportionalToNewText(t *testing.T) {
	const events, size = 2000, 100
	var f StreamFilter
	f.Add("")
	before := f.Scanned()
	for range events {
		f.Add(strings.Repeat("x", size-1) + "\n")
	}
	scanned := f.Scanned() - before
	total := int64(events * size)
	if scanned > 2*total {
		t.Fatalf("scanned %d bytes for %d bytes of new text: the filter rescans the reply", scanned, total)
	}
	if got := f.Text(); utf8.RuneCountInString(got) != protocol.MaxTextCodePoints {
		t.Fatalf("preview must cap at the limit, got %d runes", utf8.RuneCountInString(got))
	}
}

// A partial line is held back until it ends, so a fragmented control line never leaks.
func TestStreamFilterHoldsUnfinishedLine(t *testing.T) {
	var f StreamFilter
	for _, piece := range []string{"A", "T", "T", "A", "C", "H", ":", " /p"} {
		f.Add(piece)
		if got := f.Text(); strings.Contains(got, "ATTACH") || strings.Contains(got, "/p") {
			t.Fatalf("leaked %q", got)
		}
	}
	f.Add("rivate/file\n")
	if got := f.Text(); got != "" {
		t.Fatalf("control line must be dropped, got %q", got)
	}
}
