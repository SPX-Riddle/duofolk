package result

import (
	"context"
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
