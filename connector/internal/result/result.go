// Package result turns the output of a runtime into the reply of a turn.
package result

import (
	"context"
	"encoding/json"
	"os"
	"path/filepath"
	"strings"
	"unicode/utf8"

	"github.com/SPX-Riddle/duofolk/connector/internal/protocol"
)

// Uploader sends a file produced by the runtime and returns its attachment ID.
type Uploader interface {
	Upload(context.Context, protocol.Turn, string, string) (string, error)
}

// NoReply reports whether the reply is only the NO_REPLY marker.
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

// StreamReply holds the unfinished line so a fragmented ATTACH marker never leaks a local path.
func StreamReply(text string) string {
	lines := strings.Split(text, "\n")
	out := []string{}
	for _, line := range lines[:len(lines)-1] {
		trim := strings.TrimSpace(line)
		if strings.HasPrefix(trim, "ATTACH:") || NoReply(trim) {
			continue
		}
		out = append(out, line)
	}
	return Preview(strings.Join(out, "\n"), protocol.MaxTextCodePoints)
}

// StreamFilter produces the same preview as StreamReply from the text events of one turn,
// examining only the text of each event. A completed line is classified once and appended;
// the unfinished last line is held back until it ends.
type StreamFilter struct {
	out     strings.Builder
	partial string
	runes   int
	full    bool
	scanned int64
}

// Add appends one text event.
func (f *StreamFilter) Add(text string) {
	f.scanned += int64(len(text))
	if f.full {
		return
	}
	f.partial += text
	for {
		i := strings.IndexByte(f.partial, '\n')
		if i < 0 {
			return
		}
		f.line(f.partial[:i])
		f.partial = f.partial[i+1:]
	}
}

func (f *StreamFilter) line(line string) {
	trim := strings.TrimSpace(line)
	if strings.HasPrefix(trim, "ATTACH:") || NoReply(trim) {
		return
	}
	if f.out.Len() > 0 {
		f.out.WriteByte('\n')
		f.runes++
	}
	f.out.WriteString(line)
	f.runes += utf8.RuneCountInString(line)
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
	return Preview(f.out.String(), protocol.MaxTextCodePoints)
}

// Scanned reports how many bytes of event text the filter has examined in total.
func (f *StreamFilter) Scanned() int64 { return f.scanned }

// Assemble builds the reply of a turn from the runtime text and uploads the files it refers to.
func Assemble(ctx context.Context, turn protocol.Turn, text string, upload Uploader) (*protocol.Reply, string, error) {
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
		if count > 5 {
			lines = append(lines, Text(lang, NoteTooManyFiles, name))
			continue
		}
		if upload == nil {
			lines = append(lines, Text(lang, NoteNoUploads, name))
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
		suffix := "\n\n" + Text(lang, NoteFullAttached)
		if upload == nil {
			suffix = "\n\n" + Text(lang, NoteFullNoUploads)
		} else if len(body) > protocol.MaxFileBytes {
			suffix = "\n\n" + Text(lang, NoteFullTooLarge)
		} else {
			file, err := os.CreateTemp("", "duofolk-full-*")
			if err == nil {
				// Deferred so that the copy goes even when the upload panics.
				defer os.Remove(file.Name())
				_, err = file.WriteString(body)
				_ = file.Close()
				if err == nil {
					var id string
					id, err = upload.Upload(ctx, turn, file.Name(), "replyFullText")
					if err == nil {
						ids = append(ids, id)
					}
				}
			}
			if err != nil {
				suffix = "\n\n" + Text(lang, NoteFullUploadFailed)
			}
		}
		body = Preview(body, protocol.MaxTextCodePoints-utf8.RuneCountInString(suffix)) + suffix
	}
	if body == "" && len(ids) == 0 {
		return nil, "noReply", nil
	}
	return &protocol.Reply{Format: "markdown", Text: body, AttachmentIDs: ids}, "replied", nil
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
