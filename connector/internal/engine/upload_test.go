package engine

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/SPX-Riddle/duofolk/connector/internal/attach"
	"github.com/SPX-Riddle/duofolk/connector/internal/config"
	"github.com/SPX-Riddle/duofolk/connector/internal/driver"
	"github.com/SPX-Riddle/duofolk/connector/internal/protocol"
)

type uploadAPI struct{ url string }

func (a uploadAPI) Post(_ context.Context, _ string, _, result any) error {
	b, _ := json.Marshal(map[string]string{"attachmentId": "9001", "uploadUrl": a.url, "method": "PUT"})
	return json.Unmarshal(b, result)
}

// A stop while the reply's file is being uploaded ends the upload with the turn: the turn is
// cancelled at once, not after the upload's own timeout, and no temporary copy is left.
func TestStopDuringUploadCancelsTheTurnAndLeavesNoCopy(t *testing.T) {
	temp := t.TempDir()
	t.Setenv("TMPDIR", temp)
	uploading, finished := make(chan struct{}, 1), make(chan struct{})
	server := httptest.NewServer(http.HandlerFunc(func(_ http.ResponseWriter, r *http.Request) {
		uploading <- struct{}{}
		// The server learns of the client's cancellation only when it reads, so the test ends
		// the request itself.
		select {
		case <-r.Context().Done():
		case <-finished:
		}
	}))
	defer server.Close()
	defer close(finished)
	file := filepath.Join(t.TempDir(), "report.txt")
	if err := os.WriteFile(file, []byte("report"), 0600); err != nil {
		t.Fatal(err)
	}
	d := newDriver(func(context.Context, chan<- driver.Event, <-chan struct{}) (driver.Outcome, error) {
		return driver.Outcome{Text: "Here it is\nATTACH: " + file}, nil
	})
	tr := &memoryTransport{}
	files := &attach.Transfer{Root: t.TempDir(), API: uploadAPI{url: server.URL}}
	e := New(context.Background(), d, tr, files, Options{Agent: config.Agent{ID: "1", Runtime: "codex"}})
	t.Cleanup(e.Close)
	_ = e.Receive(turn("7001", "4201"))
	select {
	case <-uploading:
	case <-time.After(3 * time.Second):
		t.Fatal("the upload did not start")
	}
	start := time.Now()
	e.Cancel(locator("4201", "7001"))
	waitFor(t, "cancelled result", func() bool { return len(tr.results()) == 1 })
	if r := tr.results()[0]; r.Outcome != "cancelled" || r.Reply != nil {
		t.Fatal(r)
	}
	if elapsed := time.Since(start); elapsed > time.Second {
		t.Fatal("the upload outlived the stop", elapsed)
	}
	left, _ := os.ReadDir(temp)
	for _, entry := range left {
		if strings.HasPrefix(entry.Name(), "duofolk-") {
			t.Fatal("temporary upload copy left behind", entry.Name())
		}
	}
}

// longReplyTurn runs a turn whose reply exceeds the text limit, uploading through a server that
// answers each PUT with the next status; welcome sets the limits.
func longReplyTurn(t *testing.T, statuses []int, w *protocol.Welcome, files bool) (protocol.Result, int, string) {
	t.Helper()
	temp := t.TempDir()
	t.Setenv("TMPDIR", temp)
	var mu sync.Mutex
	puts := 0
	server := httptest.NewServer(http.HandlerFunc(func(rw http.ResponseWriter, _ *http.Request) {
		mu.Lock()
		status := statuses[min(puts, len(statuses)-1)]
		puts++
		mu.Unlock()
		rw.WriteHeader(status)
	}))
	defer server.Close()
	d := newDriver(func(context.Context, chan<- driver.Event, <-chan struct{}) (driver.Outcome, error) {
		return driver.Outcome{Text: strings.Repeat("a", 16001)}, nil
	})
	tr := &memoryTransport{}
	var transfer *attach.Transfer
	if files {
		transfer = &attach.Transfer{Root: t.TempDir(), API: uploadAPI{url: server.URL}}
	}
	e := New(context.Background(), d, tr, transfer, Options{Agent: config.Agent{ID: "1", Runtime: "codex"}})
	t.Cleanup(e.Close)
	if w != nil {
		e.Welcome(*w)
	}
	_ = e.Receive(turn("7001", "4201"))
	waitFor(t, "result", func() bool { return len(tr.results()) == 1 })
	mu.Lock()
	defer mu.Unlock()
	return tr.results()[0], puts, temp
}

func welcomeWith(fullText, fileBytes int) *protocol.Welcome {
	var w protocol.Welcome
	w.RunModeCeiling = "full"
	w.Limits.MaxAttachments, w.Limits.MaxFullTextAttachments, w.Limits.MaxFileBytes = 5, fullText, fileBytes
	return &w
}

func TestEngineFailsALongReplyWhoseFullCopyCannotBeDelivered(t *testing.T) {
	for name, c := range map[string]struct {
		statuses []int
		welcome  *protocol.Welcome
		files    bool
		puts     int
	}{
		"uploads unavailable":   {[]int{200}, nil, false, 0},
		"full text not allowed": {[]int{200}, welcomeWith(0, 20<<20), true, 0},
		"full text too large":   {[]int{200}, welcomeWith(1, 16000), true, 0},
		"upload fails twice":    {[]int{500}, nil, true, 2},
	} {
		t.Run(name, func(t *testing.T) {
			r, puts, temp := longReplyTurn(t, c.statuses, c.welcome, c.files)
			if r.Outcome != "failed" || r.Reply != nil || r.Error == nil || r.Error.Code != protocol.ErrorCodes["MESSAGE_TOO_LONG"] || puts != c.puts {
				t.Fatalf("%+v puts=%d", r, puts)
			}
			assertNoCopies(t, temp)
		})
	}
	r, puts, temp := longReplyTurn(t, []int{500, 200}, nil, true)
	if r.Outcome != "replied" || puts != 2 || len(r.Reply.AttachmentIDs) != 1 || !strings.HasSuffix(r.Reply.Text, "reply.md.)") {
		t.Fatalf("a retried upload must deliver the full copy: %+v puts=%d", r, puts)
	}
	assertNoCopies(t, temp)
}

func assertNoCopies(t *testing.T, dir string) {
	t.Helper()
	left, _ := os.ReadDir(dir)
	for _, entry := range left {
		if strings.HasPrefix(entry.Name(), "duofolk-") {
			t.Fatal("temporary copy left behind", entry.Name())
		}
	}
}

// A stop during the full-text upload is a stop, not an upload failure.
func TestStopDuringFullReplyUploadIsCancelled(t *testing.T) {
	temp := t.TempDir()
	t.Setenv("TMPDIR", temp)
	uploading, finished := make(chan struct{}, 1), make(chan struct{})
	server := httptest.NewServer(http.HandlerFunc(func(_ http.ResponseWriter, r *http.Request) {
		uploading <- struct{}{}
		select {
		case <-r.Context().Done():
		case <-finished:
		}
	}))
	defer server.Close()
	defer close(finished)
	d := newDriver(func(context.Context, chan<- driver.Event, <-chan struct{}) (driver.Outcome, error) {
		return driver.Outcome{Text: strings.Repeat("a", 16001)}, nil
	})
	tr := &memoryTransport{}
	files := &attach.Transfer{Root: t.TempDir(), API: uploadAPI{url: server.URL}}
	e := New(context.Background(), d, tr, files, Options{Agent: config.Agent{ID: "1", Runtime: "codex"}})
	t.Cleanup(e.Close)
	_ = e.Receive(turn("7001", "4201"))
	select {
	case <-uploading:
	case <-time.After(3 * time.Second):
		t.Fatal("the upload did not start")
	}
	e.Cancel(locator("4201", "7001"))
	waitFor(t, "cancelled result", func() bool { return len(tr.results()) == 1 })
	if r := tr.results()[0]; r.Outcome != "cancelled" || r.Error != nil || r.Reply != nil {
		t.Fatal(r)
	}
	assertNoCopies(t, temp)
}
