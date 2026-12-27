package result

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"unicode/utf8"

	"github.com/SPX-Riddle/duofolk/connector/internal/protocol"
)

func TestNoReply(t *testing.T) {
	for _, tc := range []struct {
		text string
		no   bool
	}{{"NO_REPLY", true}, {"  `NO_REPLY`  ", true}, {"Thinking\n\nNO_REPLY", true}, {"What is NO_REPLY?", false}, {"NO_REPLY\nReal reply", false}, {"```\nNO_REPLY\n```", false}, {"~~~text\nNO_REPLY", false}, {"```\nx\n```\nNO_REPLY", true}} {
		if NoReply(tc.text) != tc.no {
			t.Errorf("%q", tc.text)
		}
	}
}

type uploader struct{ purposes []string }

func (u *uploader) Upload(_ context.Context, _ protocol.Turn, path, purpose string) (string, error) {
	u.purposes = append(u.purposes, purpose)
	return fmt.Sprint(len(u.purposes)), nil
}
func TestPureAttachmentAndFullReply(t *testing.T) {
	temp := t.TempDir()
	t.Setenv("TMPDIR", temp)
	u := &uploader{}
	reply, outcome, err := Assemble(context.Background(), protocol.Turn{}, "ATTACH: "+filepath.Join(t.TempDir(), "report.txt"), u)
	if err != nil || outcome != "replied" || len(reply.AttachmentIDs) != 1 || reply.Text != "" {
		t.Fatal(reply, outcome, err)
	}
	reply, outcome, err = Assemble(context.Background(), protocol.Turn{}, strings.Repeat("中😀", 16000), u)
	if err != nil || outcome != "replied" || utf8.RuneCountInString(reply.Text) > 16000 || u.purposes[1] != "replyFullText" {
		t.Fatal(outcome, err)
	}
	assertEmpty(t, temp)
}

func TestAssembledChatResultsSerializeRequiredAttachmentIds(t *testing.T) {
	temp := t.TempDir()
	newFile := func(name string) string {
		t.Helper()
		path := filepath.Join(temp, name)
		if err := os.WriteFile(path, []byte("attachment"), 0600); err != nil {
			t.Fatal(err)
		}
		return path
	}
	turn := protocol.Turn{TurnType: "chat", TurnID: "7", ContextKey: "ctx"}
	turn.Conversation.ID = "4"
	check := func(text string, uploader Uploader, wantIDs int) {
		t.Helper()
		reply, outcome, err := Assemble(context.Background(), turn, text, uploader)
		if err != nil || outcome != "replied" {
			t.Fatalf("Assemble outcome=%q err=%v", outcome, err)
		}
		frame, err := protocol.NewFrame("turnResult", "", protocol.Result{
			Locator: turn.Locator(), Outcome: outcome, Reply: reply,
		})
		if err != nil {
			t.Fatal(err)
		}
		wire, err := json.Marshal(frame)
		if err != nil {
			t.Fatal(err)
		}
		var decoded struct {
			Data struct {
				Reply map[string]json.RawMessage `json:"reply"`
			} `json:"data"`
		}
		if err = json.Unmarshal(wire, &decoded); err != nil {
			t.Fatal(err)
		}
		ids, ok := decoded.Data.Reply["attachmentIds"]
		if !ok {
			t.Fatalf("chat reply omitted attachmentIds: %s", wire)
		}
		var got []string
		if err = json.Unmarshal(ids, &got); err != nil || len(got) != wantIDs {
			t.Fatalf("attachmentIds=%s count=%d want=%d err=%v", ids, len(got), wantIDs, err)
		}
	}
	check("hello", nil, 0)
	check("ATTACH: "+newFile("only.txt"), &uploader{}, 1)
	check("hello\nATTACH: "+newFile("one.txt")+"\nATTACH: "+newFile("two.txt"), &uploader{}, 2)
	paths := []string{}
	for i := 0; i < 5; i++ {
		paths = append(paths, "ATTACH: "+newFile(fmt.Sprintf("ordinary-%d.txt", i)))
	}
	check(strings.Repeat("long ", 4000)+"\n"+strings.Join(paths, "\n"), &uploader{}, 6)
}

func TestAssembledEventReplySerializesTextOnly(t *testing.T) {
	turn := protocol.Turn{TurnType: "event", TurnID: "8", ContextKey: "event:8"}
	reply, outcome, err := Assemble(context.Background(), turn, "event complete", nil)
	if err != nil || outcome != "replied" {
		t.Fatal(outcome, err)
	}
	frame, err := protocol.NewFrame("turnResult", "", protocol.Result{
		Locator: turn.Locator(), Outcome: outcome, Reply: reply,
	})
	if err != nil {
		t.Fatal(err)
	}
	wire, err := json.Marshal(frame)
	if err != nil {
		t.Fatal(err)
	}
	var decoded struct {
		Data struct {
			Reply map[string]json.RawMessage `json:"reply"`
		} `json:"data"`
	}
	if err = json.Unmarshal(wire, &decoded); err != nil {
		t.Fatal(err)
	}
	if len(decoded.Data.Reply) != 1 || string(decoded.Data.Reply["text"]) != `"event complete"` {
		t.Fatalf("event reply must contain text only: %s", wire)
	}
}

func TestConnectorNotesFollowTheOwnersLanguage(t *testing.T) {
	t.Setenv("TMPDIR", t.TempDir())
	turn := protocol.Turn{OwnerLanguage: "zh-CN"}
	reply, _, err := Assemble(context.Background(), turn, strings.Repeat("长", 16001)+"\nATTACH: relative.txt", &uploader{})
	if err != nil || !strings.HasSuffix(reply.Text, "\n\n（内容过长，完整内容见附件 reply.md。）") {
		t.Fatal(err)
	}
	reply, _, _ = Assemble(context.Background(), turn, "done\nATTACH: relative.txt", nil)
	if reply.Text != "done\n（附件发送失败：路径不是绝对路径）" {
		t.Fatal(reply.Text)
	}
	if Text("fr", NoteFullAttached) != "(Full reply attached as reply.md.)" {
		t.Fatal("an unknown language falls back to English")
	}
}

type panickingUploader struct{}

func (panickingUploader) Upload(context.Context, protocol.Turn, string, string) (string, error) {
	panic("upload failed")
}

// The copy of a long reply is removed even when the uploader panics, as a nil *attach.Transfer once did.
func TestFullReplyCopyIsRemovedWhenTheUploadPanics(t *testing.T) {
	temp := t.TempDir()
	t.Setenv("TMPDIR", temp)
	func() {
		defer func() { _ = recover() }()
		_, _, _ = Assemble(context.Background(), protocol.Turn{}, strings.Repeat("a", 20000), panickingUploader{})
		t.Fatal("the upload did not panic")
	}()
	assertEmpty(t, temp)
}

func assertEmpty(t *testing.T, dir string) {
	t.Helper()
	left, err := os.ReadDir(dir)
	if err != nil || len(left) != 0 {
		t.Fatal("temporary files left behind:", left, err)
	}
}
func TestStreamDoesNotLeakSplitAttachment(t *testing.T) {
	for _, text := range []string{"ATT", "ATTACH:", "ATTACH: /private/path", "normal\nATTACH: /private/path\n"} {
		if strings.Contains(StreamReply(text), "private") || strings.Contains(StreamReply(text), "ATTACH") {
			t.Fatal(text)
		}
	}
}
func TestThinkingBoundedUTF8(t *testing.T) {
	var thinking Thinking
	for range 100 {
		thinking.Add(strings.Repeat("😀", 1000))
	}
	v := thinking.Value()
	if !utf8.ValidString(v.Text) || len(v.Text) > 65536 || v.OriginalBytes != 400000 || !v.Truncated {
		t.Fatal(v.OriginalBytes, len(v.Text))
	}
}
func TestUnavailableUploadIsReadableFailure(t *testing.T) {
	r, out, err := Assemble(context.Background(), protocol.Turn{}, "ATTACH: /private/file", nil)
	if err != nil || out != "replied" || strings.Contains(r.Text, "/private") {
		t.Fatal(r, out, err)
	}
}

// The same samples as the server's TurnResultsTest, so both sides classify a silent reply alike.
func TestNoReplyMatchesTheServerSamples(t *testing.T) {
	for _, text := range []string{"NO_REPLY", "work\nNO_REPLY", "'NO_REPLY'", "`NO_REPLY`", "\"NO_REPLY\"", "  NO_REPLY \n", "\n\nNO_REPLY\n\n"} {
		if !NoReply(text) {
			t.Errorf("silent reply not recognized: %q", text)
		}
	}
	for _, text := range []string{"Use NO_REPLY here", "NO_REPLY then text", "> NO_REPLY", "```\nNO_REPLY\n```", "~~~text\nNO_REPLY\n~~~", "```\nNO_REPLY", "``NO_REPLY``", "NO_REPLY\n\nmore"} {
		if NoReply(text) {
			t.Errorf("ordinary text taken as silent: %q", text)
		}
	}
}

// A silent reply uploads nothing, even when it names files before the marker.
func TestSilentReplyUploadsNothing(t *testing.T) {
	u := &uploader{}
	reply, outcome, err := Assemble(context.Background(), protocol.Turn{}, "ATTACH: /tmp/report.txt\nNO_REPLY", u)
	if err != nil || outcome != "noReply" || reply != nil || len(u.purposes) != 0 {
		t.Fatal(reply, outcome, err, u.purposes)
	}
}

// Ordinary text shows without waiting for a newline; only a line that may still become a
// control line is held.
func TestStreamShowsAnUnfinishedLineUnlessItMayBeControl(t *testing.T) {
	var f StreamFilter
	for _, step := range []struct{ add, want string }{
		{"Hel", "Hel"},
		{"lo", "Hello"},
		{"\nNO", "Hello"},
		{"_REPLY", "Hello"},
		{" is a marker", "Hello\nNO_REPLY is a marker"},
		{"\n\"NO_REP", "Hello\nNO_REPLY is a marker"},
		{"LY\"\n", "Hello\nNO_REPLY is a marker"},
		{"ATT", "Hello\nNO_REPLY is a marker"},
		{"ACH: /secret", "Hello\nNO_REPLY is a marker"},
		{"\nAT", "Hello\nNO_REPLY is a marker"},
		{"LAS", "Hello\nNO_REPLY is a marker\nATLAS"},
	} {
		f.Add(step.add)
		if got := f.Text(); got != step.want {
			t.Fatalf("after %q: preview %q, want %q", step.add, got, step.want)
		}
	}
}

func TestAttachmentLimitsFollowWelcome(t *testing.T) {
	dir := t.TempDir()
	paths := []string{}
	for i := range 6 {
		path := filepath.Join(dir, fmt.Sprintf("f%d.txt", i))
		if err := os.WriteFile(path, []byte(strings.Repeat("x", 10+i)), 0600); err != nil {
			t.Fatal(err)
		}
		paths = append(paths, "ATTACH: "+path)
	}
	// A sixth ordinary file is refused by its position, never accepted as the full-text slot.
	u := &uploader{}
	reply, _, err := AssembleWithin(context.Background(), protocol.Turn{}, strings.Join(paths, "\n"), u, DefaultLimits)
	if err != nil || len(reply.AttachmentIDs) != 5 || !strings.Contains(reply.Text, "f5.txt, maximum 5 files") ||
		strings.Contains(strings.Join(u.purposes, ","), "replyFullText") {
		t.Fatal(reply, err, u.purposes)
	}
	// A smaller welcome limit applies to the count and to the size of each file.
	u = &uploader{}
	limits := Within(2, 1, 10)
	reply, _, err = AssembleWithin(context.Background(), protocol.Turn{}, strings.Join(paths[:3], "\n"), u, limits)
	if err != nil || len(reply.AttachmentIDs) != 1 || !strings.Contains(reply.Text, "f2.txt, maximum 2 files") ||
		!strings.Contains(reply.Text, "f1.txt, file exceeds 10 B") {
		t.Fatal(reply, err)
	}
	if Within(9, 3, 1<<40) != DefaultLimits {
		t.Fatal("a welcome cannot raise the protocol maximums")
	}
}

type failingUploader struct{ calls int }

func (u *failingUploader) Upload(context.Context, protocol.Turn, string, string) (string, error) {
	u.calls++
	return "", fmt.Errorf("upload rejected")
}

// A long reply whose full copy cannot be uploaded is retried once and then fails the turn, so the
// reply is never published as a truncated preview alone. The copy is removed.
func TestFullReplyUploadFailureFailsTheTurn(t *testing.T) {
	temp := t.TempDir()
	t.Setenv("TMPDIR", temp)
	u := &failingUploader{}
	reply, _, err := Assemble(context.Background(), protocol.Turn{}, strings.Repeat("a", 16001), u)
	var failure *protocol.Error
	if reply != nil || !errors.As(err, &failure) || failure.Name != "MESSAGE_TOO_LONG" || u.calls != 2 {
		t.Fatal(reply, err, u.calls)
	}
	assertEmpty(t, temp)
}

type blockingUploader struct{ entered chan struct{} }

func (u blockingUploader) Upload(ctx context.Context, _ protocol.Turn, _, _ string) (string, error) {
	close(u.entered)
	<-ctx.Done()
	return "", ctx.Err()
}

// Stopping the turn during the full-text upload ends it at once and leaves no copy behind.
func TestCancelDuringFullReplyUploadLeavesNoTemporaryFile(t *testing.T) {
	temp := t.TempDir()
	t.Setenv("TMPDIR", temp)
	ctx, cancel := context.WithCancel(context.Background())
	u := blockingUploader{entered: make(chan struct{})}
	go func() { <-u.entered; cancel() }()
	_, _, err := Assemble(ctx, protocol.Turn{}, strings.Repeat("a", 16001), u)
	if !errors.Is(err, context.Canceled) {
		t.Fatal(err)
	}
	assertEmpty(t, temp)
}

// Every way a long reply can miss its full copy fails the turn instead of sending a truncated
// preview. Only an actual upload failure is retried; a stop is reported as the stop.
func TestLongReplyIsNeverPublishedWithoutItsFullCopy(t *testing.T) {
	long := strings.Repeat("a", 16001)
	for name, c := range map[string]struct {
		upload  Uploader
		limits  Limits
		uploads int
		note    string
	}{
		"uploads unavailable":   {nil, DefaultLimits, 0, "uploads are unavailable"},
		"full text not allowed": {&failingUploader{}, Within(5, 0, 0), 0, "uploads are unavailable"},
		"full text too large":   {&failingUploader{}, Within(5, 1, 16000), 0, "exceeds 16000 B"},
		"upload fails twice":    {&failingUploader{}, DefaultLimits, 2, "uploading the full reply failed"},
	} {
		t.Run(name, func(t *testing.T) {
			temp := t.TempDir()
			t.Setenv("TMPDIR", temp)
			reply, _, err := AssembleWithin(context.Background(), protocol.Turn{}, long, c.upload, c.limits)
			var failure *protocol.Error
			if reply != nil || !errors.As(err, &failure) || failure.Name != "MESSAGE_TOO_LONG" || !strings.Contains(failure.Message, c.note) {
				t.Fatal(reply, err)
			}
			if u, ok := c.upload.(*failingUploader); ok && u.calls != c.uploads {
				t.Fatal("uploads", u.calls, "want", c.uploads)
			}
			assertEmpty(t, temp)
		})
	}
	// A retry that succeeds delivers the preview with the full copy.
	u := &flakyUploader{}
	reply, outcome, err := Assemble(context.Background(), protocol.Turn{}, long, u)
	if err != nil || outcome != "replied" || u.calls != 2 || len(reply.AttachmentIDs) != 1 ||
		!strings.HasSuffix(reply.Text, "(Full reply attached as reply.md.)") {
		t.Fatal(reply, outcome, err, u.calls)
	}
	// A short reply is sent as it is, without any upload.
	reply, outcome, err = Assemble(context.Background(), protocol.Turn{}, strings.Repeat("a", 16000), &failingUploader{})
	if err != nil || outcome != "replied" || len([]rune(reply.Text)) != 16000 {
		t.Fatal(outcome, err)
	}
}

type flakyUploader struct{ calls int }

func (u *flakyUploader) Upload(context.Context, protocol.Turn, string, string) (string, error) {
	u.calls++
	if u.calls == 1 {
		return "", fmt.Errorf("temporary failure")
	}
	return "7", nil
}

func TestSizeTextIsExact(t *testing.T) {
	for bytes, want := range map[int64]string{20 << 20: "20 MiB", 1536: "1536 B", 3 << 10: "3 KiB", 1500000: "1500000 B", 10: "10 B"} {
		if got := sizeText(bytes); got != want {
			t.Errorf("%d: %q, want %q", bytes, got, want)
		}
	}
}
