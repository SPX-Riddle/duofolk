// Package result turns the output of a runtime into the reply of a turn.
package result

import (
	"context"
	"encoding/json"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"unicode"
	"unicode/utf8"

	"github.com/SPX-Riddle/duofolk/connector/internal/protocol"
)

// Uploader sends a file produced by the runtime and returns its attachment ID.
type Uploader interface {
	Upload(context.Context, protocol.Turn, string, string) (string, error)
}

// NoReply reports whether the runtime chose not to reply: the last non-empty line outside a fenced
// code block, after one optional level of quotes or backticks, is exactly NO_REPLY. Text before
// that line does not matter; a marker inside a sentence or a fence, or followed by more text, does
// not count.
func NoReply(text string) bool {
	fenced := false
	var fence byte
	length := 0
	last := ""
	outside := false
	for _, line := range strings.Split(strings.ReplaceAll(strings.TrimSpace(text), "\r\n", "\n"), "\n") {
		v := strings.TrimSpace(line)
		if v == "" {
			continue
		}
		run := 0
		if v[0] == '`' || v[0] == '~' {
			for run < len(v) && v[run] == v[0] {
				run++
			}
		}
		delimiter := run >= 3
		outside = !fenced && !delimiter
		last = v
		if !fenced && delimiter {
			fenced = true
			fence = v[0]
			length = run
		} else if fenced && v[0] == fence && run >= length && strings.TrimSpace(v[run:]) == "" {
			fenced = false
		}
	}
	if !outside {
		return false
	}
	if len(last) >= 2 && strings.ContainsRune("\"'`", rune(last[0])) && last[0] == last[len(last)-1] {
		last = strings.TrimSpace(last[1 : len(last)-1])
	}
	return last == "NO_REPLY"
}

// Preview returns the first limit code points of s.
func Preview(s string, limit int) string {
	if utf8.RuneCountInString(s) <= limit {
		return s
	}
	return string([]rune(s)[:limit])
}

// StreamReply is the preview of streamed reply text. Control lines are left out. The unfinished
// last line is shown at once unless it may still become a control line, so a fragmented ATTACH
// marker never leaks a local path and ordinary text without a newline is not held back.
func StreamReply(text string) string {
	lines := strings.Split(text, "\n")
	out := []string{}
	for _, line := range lines[:len(lines)-1] {
		if control(line) {
			continue
		}
		out = append(out, line)
	}
	if last := lines[len(lines)-1]; !mayBeControl(last) {
		out = append(out, last)
	}
	return Preview(strings.Join(out, "\n"), protocol.MaxTextCodePoints)
}

// WithoutControlLines returns text without its ATTACH and NO_REPLY control lines, uncapped. Text
// that leaves the reply for the reasoning goes through it, so a control line, or the local path in
// one, never reaches the thinking. The last line counts as complete: the text has ended.
func WithoutControlLines(text string) string {
	lines := strings.Split(text, "\n")
	kept := lines[:0]
	for _, line := range lines {
		if !control(line) {
			kept = append(kept, line)
		}
	}
	return strings.Join(kept, "\n")
}

func control(line string) bool {
	trim := strings.TrimSpace(line)
	return strings.HasPrefix(trim, "ATTACH:") || NoReply(trim)
}

// mayBeControl reports whether an unfinished line can still turn into a control line.
func mayBeControl(line string) bool {
	v := strings.TrimSpace(line)
	if v == "" || strings.HasPrefix(v, "ATTACH:") || strings.HasPrefix("ATTACH:", v) || strings.HasPrefix("NO_REPLY", v) {
		return true
	}
	if q := v[0]; q == '"' || q == '\'' || q == '`' {
		inner := v[1:]
		if n := len(inner); n > 0 && inner[n-1] == q {
			inner = inner[:n-1]
		}
		return strings.HasPrefix("NO_REPLY", strings.TrimSpace(inner))
	}
	return false
}

// StreamFilter produces the same preview as StreamReply from the text events of one turn,
// examining only the text of each event. A line is held back only while it may still become a
// control line; once it cannot, it and the rest of it are appended as they arrive.
type StreamFilter struct {
	out     strings.Builder
	partial string
	// open is set while the unfinished line is already in out; dropping while it is an ATTACH
	// line, whose rest is discarded as it arrives instead of being collected.
	open, dropping bool
	runes          int
	full           bool
	// capped is the preview once full: out no longer changes, so it is cut only once.
	capped  string
	scanned int64
}

// Add appends one text event.
func (f *StreamFilter) Add(text string) {
	f.scanned += int64(len(text))
	for !f.full {
		piece, rest, ended := strings.Cut(text, "\n")
		switch {
		case f.open:
			f.write(piece)
		case f.dropping:
		case ended:
			f.line(f.partial + piece)
		default:
			f.partial += piece
			if strings.HasPrefix(strings.TrimLeftFunc(f.partial, unicode.IsSpace), "ATTACH:") {
				f.partial, f.dropping = "", true
			} else if !mayBeControl(f.partial) {
				f.separate()
				f.write(f.partial)
				f.partial, f.open = "", true
			}
		}
		if !ended {
			return
		}
		f.partial, f.open, f.dropping = "", false, false
		text = rest
	}
}

func (f *StreamFilter) line(line string) {
	if control(line) {
		return
	}
	f.separate()
	f.write(line)
}

func (f *StreamFilter) separate() {
	if f.out.Len() > 0 {
		f.write("\n")
	}
}

func (f *StreamFilter) write(text string) {
	f.out.WriteString(text)
	f.runes += utf8.RuneCountInString(text)
	if f.runes > protocol.MaxTextCodePoints {
		f.full = true
	}
}

// Text returns the preview so far, capped at MaxTextCodePoints. Below the cap it returns
// the buffered text directly, so an event never costs a scan of what came before it.
func (f *StreamFilter) Text() string {
	if f.runes <= protocol.MaxTextCodePoints {
		return f.out.String()
	}
	if f.capped == "" {
		f.capped = Preview(f.out.String(), protocol.MaxTextCodePoints)
	}
	return f.capped
}

// Scanned reports how many bytes of event text the filter has examined in total.
func (f *StreamFilter) Scanned() int64 { return f.scanned }

// Limits are the attachment limits of the connection, from welcome.
type Limits struct {
	Attachments         int
	FullTextAttachments int
	FileBytes           int64
}

// DefaultLimits are the protocol maximums.
var DefaultLimits = Limits{Attachments: 5, FullTextAttachments: 1, FileBytes: protocol.MaxFileBytes}

// Within returns the limits a welcome declares, never above the protocol maximums.
func Within(attachments, fullText int, fileBytes int64) Limits {
	l := DefaultLimits
	if attachments > 0 {
		l.Attachments = min(attachments, l.Attachments)
	}
	if fullText >= 0 {
		l.FullTextAttachments = min(fullText, l.FullTextAttachments)
	}
	if fileBytes > 0 {
		l.FileBytes = min(fileBytes, l.FileBytes)
	}
	return l
}

// Assemble builds the reply of a turn within the protocol maximums.
func Assemble(ctx context.Context, turn protocol.Turn, text string, upload Uploader) (*protocol.Reply, string, error) {
	return AssembleWithin(ctx, turn, text, upload, DefaultLimits)
}

// AssembleWithin builds the reply of a turn from the runtime text and uploads the files it refers
// to. A silent reply is decided first, so it uploads nothing.
func AssembleWithin(ctx context.Context, turn protocol.Turn, text string, upload Uploader, limits Limits) (*protocol.Reply, string, error) {
	if NoReply(text) {
		return nil, "noReply", nil
	}
	lang := turn.OwnerLanguage
	lines := []string{}
	ids := []string{}
	count := 0
	for _, line := range strings.Split(text, "\n") {
		trim := strings.TrimSpace(line)
		if !strings.HasPrefix(trim, "ATTACH: ") {
			lines = append(lines, line)
			continue
		}
		path := strings.TrimSpace(strings.TrimPrefix(trim, "ATTACH: "))
		if !filepath.IsAbs(path) {
			lines = append(lines, Text(lang, NoteInvalidPath))
			continue
		}
		count++
		name := filepath.Base(path)
		if count > limits.Attachments {
			lines = append(lines, Text(lang, NoteTooManyFiles, name, limits.Attachments))
			continue
		}
		if upload == nil {
			lines = append(lines, Text(lang, NoteNoUploads, name))
			continue
		}
		if info, err := os.Stat(path); err == nil && info.Size() > limits.FileBytes {
			lines = append(lines, Text(lang, NoteFileTooLarge, name, sizeText(limits.FileBytes)))
			continue
		}
		id, err := upload.Upload(ctx, turn, path, "normal")
		if err != nil {
			lines = append(lines, Text(lang, NoteUploadFailed, name))
			continue
		}
		ids = append(ids, id)
	}
	body := strings.TrimSpace(strings.Join(lines, "\n"))
	if utf8.RuneCountInString(body) > protocol.MaxTextCodePoints {
		// A long reply is published only with its full copy, never as a truncated preview alone.
		// Where the copy cannot be attached at all, the turn fails at once, without an upload.
		switch {
		case upload == nil || limits.FullTextAttachments == 0:
			return nil, "", protocol.Fail("MESSAGE_TOO_LONG", Text(lang, NoteFullNoUploads))
		case int64(len(body)) > limits.FileBytes:
			return nil, "", protocol.Fail("MESSAGE_TOO_LONG", Text(lang, NoteFullTooLarge, sizeText(limits.FileBytes)))
		}
		id, err := uploadFull(ctx, turn, body, upload)
		if err != nil {
			return nil, "", err
		}
		ids = append(ids, id)
		suffix := "\n\n" + Text(lang, NoteFullAttached)
		body = Preview(body, protocol.MaxTextCodePoints-utf8.RuneCountInString(suffix)) + suffix
	}
	if body == "" && len(ids) == 0 {
		return nil, "noReply", nil
	}
	return &protocol.Reply{Format: "markdown", Text: body, AttachmentIDs: ids}, "replied", nil
}

// sizeText writes a byte limit for a note: whole MiB or KiB when exact, otherwise bytes.
func sizeText(bytes int64) string {
	switch {
	case bytes >= 1<<20 && bytes%(1<<20) == 0:
		return strconv.FormatInt(bytes>>20, 10) + " MiB"
	case bytes >= 1<<10 && bytes%(1<<10) == 0:
		return strconv.FormatInt(bytes>>10, 10) + " KiB"
	}
	return strconv.FormatInt(bytes, 10) + " B"
}

// uploadFull uploads the complete reply as reply.md. A failed upload is tried once more; the
// upload is idempotent per turn and file, so the retry cannot attach it twice. When both fail the
// turn fails: the reply must not be published as a truncated preview alone.
func uploadFull(ctx context.Context, turn protocol.Turn, body string, upload Uploader) (string, error) {
	file, err := os.CreateTemp("", "duofolk-full-*")
	if err != nil {
		return "", err
	}
	// Deferred so that the copy goes even when the upload panics.
	defer os.Remove(file.Name())
	_, err = file.WriteString(body)
	if closeErr := file.Close(); err == nil {
		err = closeErr
	}
	if err != nil {
		return "", err
	}
	for attempt := 0; attempt < 2; attempt++ {
		id, err := upload.Upload(ctx, turn, file.Name(), "replyFullText")
		if err == nil {
			return id, nil
		}
		if ctx.Err() != nil {
			return "", ctx.Err()
		}
	}
	return "", protocol.Fail("MESSAGE_TOO_LONG", Text(turn.OwnerLanguage, NoteFullUploadFailed))
}

// Thinking retains the first 16 KiB and last 48 KiB without retaining unlimited output.
type Thinking struct {
	head, tail []byte
	total      int64
}

// Add appends reasoning text, keeping only its head and tail.
func (t *Thinking) Add(s string) {
	b := []byte(s)
	t.total += int64(len(b))
	if len(t.head) < 16384 {
		n := min(16384-len(t.head), len(b))
		t.head = append(t.head, b[:n]...)
		b = b[n:]
	}
	t.tail = append(t.tail, b...)
	if len(t.tail) > 49152 {
		t.tail = t.tail[len(t.tail)-49152:]
	}
}

// Value returns the retained reasoning, or nil if there was none.
func (t *Thinking) Value() *protocol.Thinking {
	if t.total == 0 {
		return nil
	}
	b := append(append([]byte{}, t.head...), t.tail...)
	text := strings.ToValidUTF8(string(b), "")
	return &protocol.Thinking{Text: text, OriginalBytes: t.total, Truncated: t.total > 65536}
}

// CheckFrame reports an error if frame would exceed the frame size limit.
func CheckFrame(frame protocol.Frame) error {
	b, err := json.Marshal(frame)
	if err != nil {
		return err
	}
	if len(b) > protocol.MaxFrameBytes {
		return protocol.Fail("MESSAGE_TOO_LONG", "result frame exceeds 1 MiB")
	}
	return nil
}
