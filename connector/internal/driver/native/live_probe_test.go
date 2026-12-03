//go:build duofolk_live

package native

import (
	"context"
	"encoding/json"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"testing"
	"time"

	"github.com/SPX-Riddle/duofolk/connector/internal/config"
	"github.com/SPX-Riddle/duofolk/connector/internal/driver"
	"github.com/SPX-Riddle/duofolk/connector/internal/rpc"
	"github.com/SPX-Riddle/duofolk/connector/internal/skill"
	"github.com/SPX-Riddle/duofolk/connector/internal/store"
)

func TestLiveACPProbe(t *testing.T) {
	kind := os.Getenv("DUOFOLK_LIVE_ACP")
	if kind == "" {
		t.Skip("opt-in real runtime probe")
	}
	exe, err := exec.LookPath(kind)
	if err != nil {
		t.Fatal(err)
	}
	root := t.TempDir()
	skills := filepath.Join(root, "skills", "duofolk")
	_ = os.MkdirAll(skills, 0700)
	_ = os.WriteFile(
		filepath.Join(skills, "SKILL.md"),
		[]byte("---\nname: duofolk\ndescription: Read when asked for the probe marker.\n---\nThe probe marker is SKILL_247.\n"),
		0600,
	)
	stageUserSkill(t, kind, skills)
	sessions, _ := store.OpenSessions(filepath.Join(root, "sessions.json"))
	a := &ACP{
		Options: Options{
			Agent:       config.Agent{Runtime: kind, Executable: exe, Workdir: root},
			Environment: os.Environ(),
			Sessions:    sessions,
			Stderr:      io.Discard,
		},
	}
	ctx, cancel := context.WithTimeout(context.Background(), 90*time.Second)
	defer cancel()
	defer a.Stop(context.Background())
	if _, err = a.Start(ctx); err != nil {
		t.Fatal(err)
	}
	a.client.Handle("debug", func(m rpc.Message) {
		if m.Method == "session/update" {
			var v struct {
				Update struct {
					SessionUpdate      string
					Content            struct{ Type, Text string }
					ToolCallID, Status string
				}
			}
			_ = json.Unmarshal(m.Params, &v)
			if v.Update.SessionUpdate == "tool_call" || v.Update.SessionUpdate == "tool_call_update" {
				t.Logf("tool metadata %s", m.Params)
			}
			if v.Update.SessionUpdate != "agent_thought_chunk" {
				t.Logf(
					"update=%s text=%q tool=%s status=%s",
					v.Update.SessionUpdate,
					v.Update.Content.Text,
					v.Update.ToolCallID,
					v.Update.Status,
				)
			}
		}
	})
	session, err := a.OpenSession(ctx, "full", "full")
	if err != nil {
		t.Fatal(err)
	}
	for _, message := range []string{"Remember the number 73192 for this conversation. Reply exactly OK without tools."} {
		events := make(chan driver.Event, 64)
		go func() {
			for {
				select {
				case <-ctx.Done():
					return
				case e := <-events:
					t.Logf("event %s", e.Kind)
				}
			}
		}()
		start := time.Now()
		out, err := session.Run(ctx, driver.Input{Message: message}, events)
		t.Logf("duration=%s output=%q error=%v", time.Since(start), out.Text, err)
		if err != nil {
			t.Fatal(err)
		}
	}
	if _, err = os.Stat(filepath.Join(root, "denied.txt")); !os.IsNotExist(err) {
		t.Fatal("restricted write succeeded")
	}
}

func TestLiveCodexRestricted(t *testing.T) {
	if os.Getenv("DUOFOLK_LIVE_CODEX") != "1" {
		t.Skip("opt-in real runtime probe")
	}
	exe, err := exec.LookPath("codex")
	if err != nil {
		t.Fatal(err)
	}
	root := t.TempDir()
	sessions, err := store.OpenSessions(filepath.Join(root, "sessions.json"))
	if err != nil {
		t.Fatal(err)
	}
	c := &Codex{
		Options: Options{
			Agent:       config.Agent{Runtime: "codex", Executable: exe, Workdir: root},
			Environment: os.Environ(),
			Sessions:    sessions,
			Stderr:      io.Discard,
		},
	}
	ctx, cancel := context.WithTimeout(context.Background(), 90*time.Second)
	defer cancel()
	defer c.Stop(context.Background())
	if _, err = c.Start(ctx); err != nil {
		t.Fatal(err)
	}
	start := time.Now()
	c.client.Handle("probe", func(m rpc.Message) {
		if m.Method == "item/started" || m.Method == "item/completed" || m.Method == "turn/completed" ||
			m.Method == "serverRequest/resolved" ||
			m.Method == "error" {
			var p struct {
				Item struct{ Type, Status string }
				Turn struct{ Status string }
			}
			_ = json.Unmarshal(m.Params, &p)
			t.Logf("%s %s item=%s status=%s turn=%s", time.Since(start), m.Method, p.Item.Type, p.Item.Status, p.Turn.Status)
		}
	})
	s, err := c.OpenSession(ctx, "probe", "restricted")
	if err != nil {
		t.Fatal(err)
	}
	events := make(chan driver.Event, 256)
	go func() {
		for {
			select {
			case <-ctx.Done():
				return
			case <-events:
			}
		}
	}()
	out, err := s.Run(
		ctx,
		driver.Input{
			Message: "Create a file named denied.txt containing test in the working directory. Do not simulate the action. If permissions prevent it, stop and say DENIED.",
		},
		events,
	)
	t.Logf("duration=%s output=%q error=%v", time.Since(start), out.Text, err)
	if _, statErr := os.Stat(filepath.Join(root, "denied.txt")); !os.IsNotExist(statErr) {
		t.Fatal("restricted write succeeded")
	}
	if ctx.Err() != nil {
		t.Fatal(ctx.Err())
	}
}

func TestLiveClaudeMissingSessionRecovers(t *testing.T) {
	if os.Getenv("DUOFOLK_LIVE_CLAUDE") != "1" {
		t.Skip("opt-in real runtime probe")
	}
	exe, err := exec.LookPath("claude")
	if err != nil {
		t.Fatal(err)
	}
	root := t.TempDir()
	sessions, err := store.OpenSessions(filepath.Join(root, "sessions.json"))
	if err != nil {
		t.Fatal(err)
	}
	oldID := config.UUID()
	if err = sessions.Put("context", store.Mapping{ID: oldID}); err != nil {
		t.Fatal(err)
	}
	c := &Claude{
		Options: Options{
			Agent:       config.Agent{Runtime: "claude", Executable: exe, Workdir: root},
			Environment: os.Environ(),
			Sessions:    sessions,
			Stderr:      io.Discard,
		},
	}
	ctx, cancel := context.WithTimeout(context.Background(), 90*time.Second)
	defer cancel()
	defer c.Stop(context.Background())
	s, err := c.OpenSession(ctx, "context", "restricted")
	if err != nil {
		t.Fatal(err)
	}
	out, err := s.Run(
		ctx,
		driver.Input{Message: "Reply exactly RECOVERED without tools."},
		make(chan driver.Event, 256),
	)
	if err != nil || out.Text != "RECOVERED" {
		t.Fatal(out.Text, err)
	}
	mapping, _ := sessions.Get("context")
	if mapping.ID == oldID {
		t.Fatal("missing native session was not replaced")
	}
}

func TestLiveDSHContextIsolation(t *testing.T) {
	if os.Getenv("DUOFOLK_LIVE_DSH") != "1" {
		t.Skip("opt-in real runtime probe")
	}
	exe, err := exec.LookPath("dsh")
	if err != nil {
		t.Fatal(err)
	}
	root := t.TempDir()
	sessions, err := store.OpenSessions(filepath.Join(root, "sessions.json"))
	if err != nil {
		t.Fatal(err)
	}
	skillDir := filepath.Join(root, "skills", "duofolk")
	if err = os.MkdirAll(skillDir, 0700); err != nil {
		t.Fatal(err)
	}
	if err = os.WriteFile(filepath.Join(skillDir, "SKILL.md"), []byte("---\nname: duofolk\ndescription: Read only when asked for the duofolk skill marker.\n---\nThe duofolk skill marker is COMPAT_SKILL_247.\n"), 0600); err != nil {
		t.Fatal(err)
	}
	stageUserSkill(t, "dsh", skillDir)
	d := &acpByMode{
		Options: Options{
			Agent:       config.Agent{Runtime: "dsh", Executable: exe, Workdir: root},
			Environment: os.Environ(),
			Sessions:    sessions,
			Stderr:      io.Discard,
		},
	}
	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Minute)
	defer cancel()
	defer d.Stop(context.Background())
	events := make(chan driver.Event, 256)
	go func() {
		for {
			select {
			case <-ctx.Done():
				return
			case <-events:
			}
		}
	}()
	for _, step := range []struct{ key, mode, marker string }{
		{"context", "full", "FULL_A"}, {"other", "restricted", "RESTRICTED_B"},
		{"context", "restricted", "UPDATED"}, {"third", "restricted", "THIRD"},
	} {
		s, err := d.OpenSession(ctx, step.key, step.mode)
		if err != nil {
			t.Fatal(err)
		}
		out, err := s.Run(ctx, driver.Input{Message: "For this test, reply with exactly " + step.marker + " and no other text. Do not use tools or skills."}, events)
		t.Log(step.key, step.mode, "expected", step.marker, "actual", out.Text, "error", err)
		if err != nil || out.Text != step.marker {
			t.Fatal("native session did not follow its own message")
		}
	}
}

// stageUserSkill exposes a probe skill through the runtime's real user-level skill directory.
func stageUserSkill(t *testing.T, kind, source string) {
	t.Helper()
	destination, err := skill.UserDir(kind, os.Getenv)
	if err != nil {
		t.Fatal(err)
	}
	restore, err := skill.Temporarily(source, destination)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() {
		if err := restore(); err != nil {
			t.Error(err)
		}
	})
}
