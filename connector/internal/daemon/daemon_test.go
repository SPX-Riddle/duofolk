//go:build duofolk_fake

package daemon

import (
	"archive/tar"
	"bytes"
	"compress/gzip"
	"context"
	"os"
	"path/filepath"
	"testing"
	"time"

	"github.com/SPX-Riddle/duofolk/connector/internal/config"
	"github.com/SPX-Riddle/duofolk/connector/internal/control"
	"github.com/SPX-Riddle/duofolk/connector/internal/protocol"
	"github.com/SPX-Riddle/duofolk/connector/internal/skill"
	"github.com/SPX-Riddle/duofolk/connector/internal/testserver"
)

func TestDaemonFakeTurnAndLocalControl(t *testing.T) {
	server := testserver.New("/nested/chat")
	defer server.Close()
	home, err := os.MkdirTemp("", "df-test-*")
	if err != nil {
		t.Fatal(err)
	}
	defer os.RemoveAll(home)
	c, err := config.Initialize(home, server.BaseURL())
	if err != nil {
		t.Fatal(err)
	}
	exe, _ := os.Executable()
	a := config.Agent{
		ID:         "1",
		Runtime:    "codex",
		Driver:     "fake",
		RuntimeDir: filepath.Dir(exe),
		SkillDir:   filepath.Join(home, "skills", "duofolk"),
		Workdir:    home,
	}
	if err = config.SaveAgent(home, a); err != nil {
		t.Fatal(err)
	}
	if err = config.SaveCredential(home, c, "1", "dfa_test"); err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	done := make(chan error, 1)
	d := &Daemon{Home: home}
	go func() { done <- d.Run(ctx) }()
	var peer *testserver.Peer
	select {
	case peer = <-server.Connections:
	case <-time.After(5 * time.Second):
		t.Fatal("no connection")
	}
	turn := protocol.Turn{TurnType: "chat", TurnID: "7", ContextKey: "context"}
	turn.Conversation.ID = "10"
	turn.Conversation.Kind = "direct"
	turn.Trigger.MessageID = "5"
	turn.Trigger.ConversationSeq = "6"
	turn.Trigger.SenderID = "9"
	turn.Trigger.SentAt = protocol.UTC(time.Date(2026, 10, 30, 8, 0, 0, 0, time.UTC))
	turn.Prompt.Version = "2026.10.1"
	turn.Prompt.Message = "> [fake] reply hello"
	if err = protocol.Send(peer, "turn", "", turn); err != nil {
		t.Fatal(err)
	}
	deadline := time.After(5 * time.Second)
	for {
		select {
		case f := <-peer.Frames:
			if f.Type == "turnResult" {
				r, e := protocol.Decode[protocol.Result](f)
				if e != nil || r.Reply == nil || r.Reply.Text != "hello" {
					t.Fatal(r, e)
				}
				_ = protocol.Send(peer, "resultAck", "", protocol.Locator{TurnType: "chat", ConversationID: "10", TurnID: "7"})
				goto finished
			}
		case <-deadline:
			t.Fatal("no turn result")
		}
	}
finished:
	var status Status
	if err = control.Call(context.Background(), home, control.Request{Action: "status"}, &status); err != nil {
		t.Fatal(err)
	}
	if len(status.Agents) != 1 || !status.Agents[0].Online {
		t.Fatal(status)
	}
	if _, err = os.Stat(filepath.Join(home, "agents", "1", "context.env")); err != nil {
		t.Fatal(err)
	}
	cancel()
	select {
	case err = <-done:
		if err != nil {
			t.Fatal(err)
		}
	case <-time.After(10 * time.Second):
		t.Fatal("daemon did not stop")
	}
}

func TestResultReplaysAcrossSocketReconnectUntilAcknowledged(t *testing.T) {
	server := testserver.New("/nested")
	defer server.Close()
	home, err := os.MkdirTemp("", "df-replay-*")
	if err != nil {
		t.Fatal(err)
	}
	defer os.RemoveAll(home)
	c, err := config.Initialize(home, server.BaseURL())
	if err != nil {
		t.Fatal(err)
	}
	exe, _ := os.Executable()
	a := config.Agent{
		ID:         "1",
		Runtime:    "codex",
		Driver:     "fake",
		RuntimeDir: filepath.Dir(exe),
		SkillDir:   filepath.Join(home, "skills", "duofolk"),
		Workdir:    home,
	}
	if err = config.SaveAgent(home, a); err != nil {
		t.Fatal(err)
	}
	if err = config.SaveCredential(home, c, a.ID, "dfa_fixture"); err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
	defer cancel()
	d := &Daemon{Home: home}
	done := make(chan error, 1)
	go func() { done <- d.Run(ctx) }()
	defer func() { cancel(); _ = <-done }()
	peer := <-server.Connections
	v := protocol.Turn{TurnType: "chat", TurnID: "7", ContextKey: "context"}
	v.Conversation.ID = "10"
	v.Conversation.Kind = "direct"
	v.Trigger.MessageID = "5"
	v.Trigger.ConversationSeq = "6"
	v.Trigger.SenderID = "9"
	v.Trigger.SentAt = protocol.UTC(time.Date(2026, 10, 30, 8, 0, 0, 0, time.UTC))
	v.Prompt.Version = "2026.10.1"
	v.Prompt.Message = "> [fake] reply stable-result"
	f, err := protocol.NewFrame("turn", "", v)
	if err != nil {
		t.Fatal(err)
	}
	if err = peer.Send(f); err != nil {
		t.Fatal(err)
	}
	readResult := func(peer *testserver.Peer) protocol.Frame {
		for {
			select {
			case frame := <-peer.Frames:
				if frame.Type == "turnResult" {
					return frame
				}
			case <-ctx.Done():
				t.Fatal("result missing")
			}
		}
	}
	first := readResult(peer)
	if err = peer.Close(4001); err != nil {
		t.Fatal(err)
	}
	select {
	case peer = <-server.Connections:
	case <-ctx.Done():
		t.Fatal("no reconnect")
	}
	hello, _ := protocol.Decode[struct {
		ActiveTurns []protocol.Locator `json:"activeTurns"`
	}](peer.Hello)
	if len(hello.ActiveTurns) != 1 || hello.ActiveTurns[0].TurnType != "chat" || hello.ActiveTurns[0].TurnID != "7" {
		t.Fatal("reconnect must report the turn awaiting its result acknowledgement", hello)
	}
	second := readResult(peer)
	if first.ID != second.ID || !bytes.Equal(first.Data, second.Data) {
		t.Fatal("result changed across reconnect")
	}
	if err = protocol.Send(peer, "resultAck", "", protocol.Locator{TurnType: "chat", ConversationID: "10", TurnID: "7"}); err != nil {
		t.Fatal(err)
	}
	if err = peer.Send(f); err != nil {
		t.Fatal(err)
	}
	time.Sleep(100 * time.Millisecond)
	data, err := os.ReadFile(filepath.Join(home, "agents", "1", "fake-inputs.jsonl"))
	if err != nil || bytes.Count(data, []byte{'\n'}) != 1 {
		t.Fatal("duplicate delivery reran the native turn", err)
	}
}

// installSkill places a skill tree of the given release directly, as an install would.
func installSkill(t *testing.T, dir, publishedAt string) {
	t.Helper()
	var archive bytes.Buffer
	gz := gzip.NewWriter(&archive)
	w := tar.NewWriter(gz)
	body := []byte("skill " + publishedAt)
	if err := w.WriteHeader(&tar.Header{Name: "duofolk/SKILL.md", Mode: 0600, Size: int64(len(body))}); err != nil {
		t.Fatal(err)
	}
	_, _ = w.Write(body)
	_ = w.Close()
	_ = gz.Close()
	path := filepath.Join(t.TempDir(), "skill.tar.gz")
	if err := os.WriteFile(path, archive.Bytes(), 0600); err != nil {
		t.Fatal(err)
	}
	if err := skill.InstallRelease(path, dir, publishedAt); err != nil {
		t.Fatal(err)
	}
}

// hello carries the current update setting and the installed skill's release; a skill updated
// while the service runs is reported at the next connection.
func TestHelloReportsTheInstalledSkillAfterAHotUpdate(t *testing.T) {
	server := testserver.New("")
	defer server.Close()
	// A short home keeps the control socket path within the platform limit.
	home, err := os.MkdirTemp("", "df-test-*")
	if err != nil {
		t.Fatal(err)
	}
	defer os.RemoveAll(home)
	c, err := config.Initialize(home, server.BaseURL())
	if err != nil {
		t.Fatal(err)
	}
	c.AutoUpdate = false
	if err = config.Save(home, c); err != nil {
		t.Fatal(err)
	}
	exe, _ := os.Executable()
	a := config.Agent{ID: "1", Runtime: "codex", Driver: "fake", RuntimeDir: filepath.Dir(exe),
		SkillDir: filepath.Join(home, "skills", "duofolk"), Workdir: home}
	if err = config.SaveAgent(home, a); err != nil {
		t.Fatal(err)
	}
	if err = config.SaveCredential(home, c, a.ID, "dfa_fixture"); err != nil {
		t.Fatal(err)
	}
	installSkill(t, a.SkillDir, "2026-12-01 08:00:00")
	ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
	defer cancel()
	d := &Daemon{Home: home}
	done := make(chan error, 1)
	go func() { done <- d.Run(ctx) }()
	defer func() { cancel(); _ = <-done }()
	client := func(peer *testserver.Peer) protocol.ClientInfo {
		v, err := protocol.Decode[struct {
			Client protocol.ClientInfo `json:"client"`
		}](peer.Hello)
		if err != nil {
			t.Fatal(err)
		}
		return v.Client
	}
	var peer *testserver.Peer
	select {
	case peer = <-server.Connections:
	case <-ctx.Done():
		t.Fatal("no connection")
	}
	first := client(peer)
	if first.AutoUpdate == nil || *first.AutoUpdate || first.Skill == nil ||
		first.Skill.ReleasedAtMs != time.Date(2026, 12, 1, 8, 0, 0, 0, time.UTC).UnixMilli() {
		t.Fatalf("%+v", first)
	}
	installSkill(t, a.SkillDir, "2026-12-09 08:00:00")
	c.AutoUpdate = true
	if err = config.Save(home, c); err != nil {
		t.Fatal(err)
	}
	_ = peer.Close(4001)
	var second protocol.ClientInfo
	select {
	case p := <-server.Connections:
		second = client(p)
	case <-ctx.Done():
		t.Fatal("no reconnection")
	}
	if second.AutoUpdate == nil || !*second.AutoUpdate || second.Skill == nil ||
		second.Skill.ReleasedAtMs != time.Date(2026, 12, 9, 8, 0, 0, 0, time.UTC).UnixMilli() {
		t.Fatalf("the reconnect reported a stale skill or setting: %+v", second)
	}
}
