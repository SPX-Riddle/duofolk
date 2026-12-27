package native

import (
	"bufio"
	"context"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/SPX-Riddle/duofolk/connector/internal/driver"
	"github.com/SPX-Riddle/duofolk/connector/internal/rpc"
)

type recordedTurn struct {
	input    rpc.Message
	output   []json.RawMessage
	expected string
	failed   bool
	id       string
}

func firstRecordedTurn(t *testing.T, kind string) recordedTurn {
	t.Helper()
	return recordedTurnWhere(t, kind, func(recordedTurn) bool { return true })
}

var toolMarkers = []string{`"commandExecution"`, `"tool_call"`, `"tool_use"`, `"tool_execution_start"`}

func usesTool(turn recordedTurn) bool {
	for _, frame := range turn.output {
		for _, marker := range toolMarkers {
			if strings.Contains(string(frame), marker) {
				return true
			}
		}
	}
	return false
}
func recordedTurnWhere(t *testing.T, kind string, accept func(recordedTurn) bool) recordedTurn {
	t.Helper()
	file, err := os.Open(filepath.Join("testdata", kind+".jsonl"))
	if err != nil {
		t.Fatal(err)
	}
	defer file.Close()
	var result recordedTurn
	processID := ""
	scanner := bufio.NewScanner(file)
	scanner.Buffer(make([]byte, 65536), 1<<20)
	for scanner.Scan() {
		var row struct {
			Process, Direction string
			Frame              json.RawMessage
		}
		if err = json.Unmarshal(scanner.Bytes(), &row); err != nil {
			t.Fatal(err)
		}
		var frame struct {
			rpc.Message
			Type string
		}
		if err = json.Unmarshal(row.Frame, &frame); err != nil {
			t.Fatal(err)
		}
		if processID == "" {
			if row.Direction != "input" ||
				frame.Method != "turn/start" && frame.Method != "session/prompt" && frame.Type != "user" && frame.Type != "prompt" {
				continue
			}
			processID = row.Process
			result.input = frame.Message
			var params struct{ ThreadID, SessionID string }
			_ = json.Unmarshal(frame.Params, &params)
			result.id = params.ThreadID + params.SessionID
			continue
		}
		if row.Process != processID || row.Direction != "output" {
			continue
		}
		result.output = append(result.output, append(json.RawMessage{}, row.Frame...))
		complete := false
		switch kind {
		case "codex":
			var p struct {
				Item struct{ Type, Text, Phase string }
				Turn struct{ Status string }
			}
			_ = json.Unmarshal(frame.Params, &p)
			if frame.Method == "item/completed" && p.Item.Type == "agentMessage" {
				result.expected = p.Item.Text
			}
			complete = frame.Method == "turn/completed"
			result.failed = complete && p.Turn.Status == "failed"
		case "claude":
			var p struct {
				Result  string
				IsError bool `json:"is_error"`
			}
			_ = json.Unmarshal(row.Frame, &p)
			if frame.Type == "result" {
				result.expected, result.failed, complete = p.Result, p.IsError, true
			}
		case "pi":
			var p struct {
				Message struct {
					Role, StopReason string
					Content          []struct{ Type, Text string }
				}
			}
			_ = json.Unmarshal(row.Frame, &p)
			if frame.Type == "message_end" && p.Message.Role == "assistant" {
				result.expected = ""
				for _, part := range p.Message.Content {
					if part.Type == "text" {
						result.expected += part.Text
					}
				}
				result.failed = p.Message.StopReason == "error"
			}
			complete = frame.Type == "agent_settled"
		default:
			var p struct {
				Update struct {
					SessionUpdate string
					MessageID     string `json:"messageId"`
					Content       struct{ Type, Text string }
				}
			}
			_ = json.Unmarshal(frame.Params, &p)
			if p.Update.SessionUpdate == "tool_call" {
				result.expected = ""
			}
			profile, _ := lookupProfile(kind)
			if p.Update.SessionUpdate == "agent_message_chunk" && p.Update.Content.Type == "text" &&
				(!profile.TextNeedsMessageID || p.Update.MessageID != "") {
				result.expected += p.Update.Content.Text
			}
			complete = frame.Method == "" && string(frame.ID) == string(result.input.ID)
			result.failed = complete && frame.Error != nil
		}
		if complete {
			if accept(result) {
				return result
			}
			result, processID = recordedTurn{}, ""
		}
	}
	t.Fatal("recording has no matching completed turn", scanner.Err())
	return result
}

type recordedRPC struct {
	turn    recordedTurn
	handler func(rpc.Message)
}

func (r *recordedRPC) Call(_ context.Context, method string, _, response any) error {
	if method != r.turn.input.Method {
		return fmt.Errorf("unexpected recorded call %s", method)
	}
	var reply rpc.Message
	for _, raw := range r.turn.output {
		var message rpc.Message
		if err := json.Unmarshal(raw, &message); err != nil {
			return err
		}
		if message.Method != "" {
			r.handler(message)
		} else if string(message.ID) == string(r.turn.input.ID) {
			reply = message
		}
	}
	if reply.Error != nil {
		return reply.Error
	}
	return json.Unmarshal(reply.Result, response)
}
func (r *recordedRPC) Handle(_ string, handler func(rpc.Message)) { r.handler = handler }
func (r *recordedRPC) Notify(string, any) error                   { return nil }
func (r *recordedRPC) Done() <-chan struct{}                      { return nil }
func (r *recordedRPC) Close() error                               { return nil }

func TestRealRuntimeStructuralRecordings(t *testing.T) {
	kinds := []string{"codex", "claude", "pi"}
	for _, p := range acpProfiles {
		kinds = append(kinds, p.ID)
	}
	for _, tools := range []bool{false, true} {
		for _, kind := range kinds {
			replayRecording(t, kind, tools)
		}
	}
}
func replayRecording(t *testing.T, kind string, tools bool) {
	name := kind
	if tools {
		name += "/tools"
	}
	t.Run(name, func(t *testing.T) {
		recorded := firstRecordedTurn(t, kind)
		if tools {
			recorded = recordedTurnWhere(t, kind, func(turn recordedTurn) bool { return usesTool(turn) && !turn.failed })
		}
		client := &recordedRPC{turn: recorded}
		var session driver.Session
		switch kind {
		case "codex":
			session = &codexSession{client: client, id: recorded.id}
		case "claude", "pi":
			var lines strings.Builder
			for _, frame := range recorded.output {
				lines.Write(frame)
				lines.WriteByte('\n')
			}
			path := filepath.Join(t.TempDir(), "frames.jsonl")
			if err := os.WriteFile(path, []byte(lines.String()), 0600); err != nil {
				t.Fatal(err)
			}
			t.Setenv("DUOFOLK_REPLAY_FILE", path)
			if kind == "claude" {
				session = &claudeSession{process: fixtureProcess(t)}
			} else {
				session = &piSession{process: fixtureProcess(t)}
			}
		default:
			profile, _ := lookupProfile(kind)
			session = &acpSession{client: client, id: recorded.id, owner: &ACP{}, profile: profile}
		}
		ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()
		events := make(chan driver.Event, 2048)
		out, err := session.Run(ctx, driver.Input{Message: "structural replay"}, events)
		if recorded.failed {
			if err == nil {
				t.Fatal("recorded provider failure was treated as success")
			}
		} else if err != nil || out.Text != recorded.expected || out.Text == "" {
			t.Fatal("recorded final answer was not preserved", out.Text, recorded.expected, err)
		}
		close(events)
		open, started := 0, 0
		// The live preview, rebuilt from the text events and their resets, must end as the reply:
		// text before a tool call or of an earlier message is reset and moved to the reasoning.
		preview, reasoning, resets := "", "", 0
		for event := range events {
			switch {
			case event.Kind == driver.Text && event.Replace:
				reasoning += "\x00"
				preview = event.Text
				resets++
			case event.Kind == driver.Text:
				preview += event.Text
			case event.Kind == driver.Reasoning:
				reasoning += event.Text
			}
			switch event.Phase {
			case driver.ToolStart:
				open++
				started++
			case driver.ToolEnd:
				open--
			}
			// The idle timeout pauses while a tool runs, so every end needs a start.
			if open < 0 {
				t.Fatal("tool end without a start")
			}
		}
		if !recorded.failed && open != 0 {
			t.Fatal("a finished turn left a tool running", open, "of", started)
		}
		if tools && started == 0 {
			t.Fatal("recorded tool run produced no tool start")
		}
		// The recordings number each text frame, so only ACP, whose reply is its own chunks,
		// can compare the preview with the reply; the synthetic replays cover the others.
		if _, acp := lookupProfile(kind); acp && !recorded.failed && preview != out.Text {
			t.Fatalf("the preview ended as %q, the reply is %q", preview, out.Text)
		}
		if strings.Count(reasoning, "\x00") != resets {
			t.Fatal("a reset was not preceded by the retired text")
		}
	})
}
