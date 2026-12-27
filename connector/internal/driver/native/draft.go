package native

import (
	"context"
	"strings"

	"github.com/SPX-Riddle/duofolk/connector/internal/driver"
	"github.com/SPX-Riddle/duofolk/connector/internal/result"
)

// draft is the reply text of the assistant message in progress. Its text is streamed as it
// arrives. When a tool call or another assistant message follows, the draft was not the reply: it
// moves into the reasoning and a reset clears the preview, so the reply is only the last message.
type draft struct {
	text strings.Builder
	// closed is set when the message ended; text that arrives after it starts a new message.
	closed bool
	// retired is set once a draft moved to the reasoning.
	retired bool
}

// add streams text of the current message.
func (d *draft) add(ctx context.Context, events chan<- driver.Event, text string) {
	if text == "" {
		return
	}
	if d.closed {
		_ = d.retire(ctx, events)
	}
	d.text.WriteString(text)
	emit(ctx, events, driver.Event{Kind: driver.Text, Text: text})
}

// end marks the message finished. text is the message as the runtime completed it; it replaces a
// draft that was not streamed, so a later retire still moves it into the reasoning.
func (d *draft) end(text string) {
	if d.text.Len() == 0 {
		d.text.WriteString(text)
	}
	d.closed = d.text.Len() > 0
}

// retire moves the draft into the reasoning and resets the preview. Control lines stay out of the
// reasoning; the reset is sent even when nothing else is left, because the preview showed the draft.
// It reports whether there was a draft, so the driver drops it as a reply candidate too.
func (d *draft) retire(ctx context.Context, events chan<- driver.Event) bool {
	if d.text.Len() == 0 {
		d.closed = false
		return false
	}
	if text := strings.TrimRight(result.WithoutControlLines(d.text.String()), "\n"); strings.TrimSpace(text) != "" {
		emit(ctx, events, driver.Event{Kind: driver.Reasoning, Text: text + "\n"})
	}
	emit(ctx, events, driver.Event{Kind: driver.Text, Replace: true})
	d.text.Reset()
	d.closed = false
	d.retired = true
	return true
}

// superseded reports whether a draft was retired and no reply text came after it: the turn ended
// on a tool call or a message without text, so it has no reply. Whitespace is not reply text.
func (d *draft) superseded() bool {
	return d.retired && strings.TrimSpace(d.text.String()) == ""
}

// drop discards the draft without keeping it: the text was not part of this turn.
func (d *draft) drop(ctx context.Context, events chan<- driver.Event) {
	if d.text.Len() > 0 {
		emit(ctx, events, driver.Event{Kind: driver.Text, Replace: true})
	}
	d.text.Reset()
	d.closed = false
}
