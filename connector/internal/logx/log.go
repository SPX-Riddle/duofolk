// Package logx writes the connector logs with secrets masked.
package logx

import (
	"bytes"
	"fmt"
	"log/slog"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"sync"
	"time"

	"github.com/SPX-Riddle/duofolk/connector/internal/protocol"
)

// Writer rotates UTC log files without recording prompts or messages. Callers supply only operational fields.
var credentialPattern = regexp.MustCompile(
	`(?:` + regexp.QuoteMeta(
		protocol.AgentTokenPrefix,
	) + `|` + regexp.QuoteMeta(
		protocol.OnboardingPrefix,
	) + `|` + regexp.QuoteMeta(
		protocol.TicketPrefix,
	) + `)[A-Za-z0-9_-]+`,
)

// Writer appends to one log file per day in Directory, with the secrets in Secrets masked.
type Writer struct {
	Directory, Prefix string
	Secrets           []string
	mu                sync.Mutex
	cleanedDay        string
}

func (w *Writer) Write(p []byte) (int, error) {
	w.mu.Lock()
	defer w.mu.Unlock()
	if err := os.MkdirAll(w.Directory, 0700); err != nil {
		return 0, err
	}
	day := time.Now().UTC().Format("2006-01-02")
	if w.cleanedDay != day {
		if err := w.Clean(time.Now()); err != nil {
			return 0, err
		}
		w.cleanedDay = day
	}
	redacted := credentialPattern.ReplaceAll(p, []byte("[redacted]"))
	for _, s := range w.Secrets {
		if s != "" {
			redacted = bytes.ReplaceAll(redacted, []byte(s), []byte("[redacted]"))
		}
	}
	f, err := os.OpenFile(
		filepath.Join(w.Directory, w.Prefix+time.Now().UTC().Format("2006-01-02")+".log"),
		os.O_CREATE|os.O_APPEND|os.O_WRONLY,
		0600,
	)
	if err != nil {
		return 0, err
	}
	defer f.Close()
	if _, err = f.Write(redacted); err != nil {
		return 0, err
	}
	return len(p), nil
}

// Clean removes log files older than 30 days.
func (w *Writer) Clean(now time.Time) error {
	entries, err := os.ReadDir(w.Directory)
	if os.IsNotExist(err) {
		return nil
	}
	if err != nil {
		return err
	}
	for _, entry := range entries {
		if entry.IsDir() || !strings.HasPrefix(entry.Name(), w.Prefix) {
			continue
		}
		stamp := strings.TrimSuffix(strings.TrimPrefix(entry.Name(), w.Prefix), ".log")
		date, err := time.Parse("2006-01-02", stamp)
		if err == nil && now.Sub(date) > 30*24*time.Hour {
			if err = os.Remove(filepath.Join(w.Directory, entry.Name())); err != nil {
				return err
			}
		}
	}
	return nil
}

// New returns a JSON logger that writes to w.
func New(w *Writer) *slog.Logger {
	return slog.New(slog.NewJSONHandler(w, &slog.HandlerOptions{ReplaceAttr: func(groups []string, a slog.Attr) slog.Attr {
		if a.Key == slog.TimeKey {
			return slog.String(slog.TimeKey, a.Value.Time().UTC().Format("2006-01-02 15:04:05"))
		}
		return a
	}}))
}
func (w *Writer) String() string { return fmt.Sprintf("local logs in %s", w.Directory) }
