//go:build duofolk_fake

// Command e2e exercises the official connector against a running development instance.
package main

import (
	"bytes"
	"context"
	"encoding/json"
	"flag"
	"fmt"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"time"

	"github.com/SPX-Riddle/duofolk/connector/internal/buildinfo"
	"github.com/SPX-Riddle/duofolk/connector/internal/config"
	"github.com/SPX-Riddle/duofolk/connector/internal/control"
	"github.com/SPX-Riddle/duofolk/connector/internal/daemon"
	"github.com/SPX-Riddle/duofolk/connector/internal/protocol"
	"github.com/coder/websocket"
)

type Fixture struct{ BaseURL, AgentID, Credential, Cookie, ConversationID string }

func main() {
	file := flag.String("fixture", "", "private JSON fixture with base URL, Agent token, human cookie and conversation ID")
	faults := flag.Bool("faults", false, "also verify queue overflow, cancellation, reset and connector restart")
	flag.Parse()
	if *file == "" {
		panic("--fixture is required")
	}
	b, err := os.ReadFile(*file)
	must(err)
	var fixture Fixture
	must(json.Unmarshal(b, &fixture))
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Minute)
	defer cancel()
	home, err := os.MkdirTemp("", "duofolk-e2e-*")
	must(err)
	defer os.RemoveAll(home)
	_, err = config.Initialize(home, fixture.BaseURL)
	must(err)
	exe, err := os.Executable()
	must(err)
	c, err := config.Load(home)
	must(err)
	a := config.Agent{
		ID:         fixture.AgentID,
		Runtime:    "codex",
		Driver:     "fake",
		RuntimeDir: filepath.Dir(exe),
		SkillDir:   filepath.Join(home, "skills", "duofolk"),
		Workdir:    home,
	}
	must(config.SaveAgent(home, a))
	must(config.SaveCredential(home, c, a.ID, fixture.Credential))
	var stopDaemon context.CancelFunc
	var done chan error
	startDaemon := func() {
		runCtx, stop := context.WithCancel(ctx)
		stopDaemon = stop
		done = make(chan error, 1)
		d := &daemon.Daemon{Home: home}
		go func() { done <- d.Run(runCtx) }()
	}
	startDaemon()
	defer func() {
		stopDaemon()
		select {
		case _ = <-done:
		case <-time.After(10 * time.Second):
		}
	}()
	for {
		var status daemon.Status
		if control.Call(ctx, home, control.Request{Action: "status"}, &status) == nil && len(status.Agents) == 1 &&
			status.Agents[0].Online {
			break
		}
		select {
		case <-ctx.Done():
			panic("connector handshake timed out")
		case <-time.After(200 * time.Millisecond):
		}
	}
	ticket := struct {
		URL string `json:"url"`
	}{}
	must(post(ctx, fixture, "/api/v1/ws-tickets", map[string]string{"channel": "web"}, &ticket))
	socket, _, err := websocket.Dial(ctx, ticket.URL, nil)
	must(err)
	defer func() { _ = socket.CloseNow() }()
	send := func(frame protocol.Frame, err error) {
		must(err)
		raw, err := json.Marshal(frame)
		must(err)
		must(socket.Write(ctx, websocket.MessageText, raw))
	}
	send(protocol.NewFrame("hello", "", protocol.Hello{
		Protocol: protocol.Version, Client: protocol.ClientInfo{Name: "duofolk-e2e", Version: buildinfo.Version},
	}))
	_, raw, err := socket.Read(ctx)
	must(err)
	var welcome protocol.Frame
	must(json.Unmarshal(raw, &welcome))
	if welcome.Type != "welcome" {
		panic("web handshake rejected")
	}
	requestID := config.ID()
	send(protocol.NewFrame("sendMessage", requestID, message(fixture.ConversationID, requestID, "[fake] reply CONNECTOR_E2E_OK", nil)))
	accepted, replied := false, false
	for !accepted || !replied {
		_, raw, err = socket.Read(ctx)
		must(err)
		var f protocol.Frame
		must(json.Unmarshal(raw, &f))
		if f.Type == "messageRejected" || f.Type == "error" {
			panic("web message rejected: " + string(f.Data))
		}
		if f.Type == "messageAccepted" {
			accepted = true
		}
		if isReply(f, fixture.AgentID, "CONNECTOR_E2E_OK") {
			replied = true
		}
	}
	if *faults {
		verifyFaults(ctx, fixture, home, socket, send, func() {
			stopDaemon()
			select {
			case err := <-done:
				must(err)
			case <-ctx.Done():
				panic("connector did not stop")
			}
			startDaemon()
		})
	}
	fmt.Printf("{\"handshake\":true,\"webMessageAccepted\":true,\"connectorReplyReceived\":true,\"faultScenarios\":%t}\n", *faults)

}

func message(conversationID, requestID, text string, mentions []string) protocol.SendMessage {
	if mentions == nil {
		mentions = []string{}
	}
	return protocol.SendMessage{
		ConversationID: conversationID, ClientRequestID: requestID, RequestCreatedAt: protocol.UTC(time.Now()),
		Content: protocol.MessageContent{Format: "markdown", Text: text, Mentions: mentions, AttachmentIDs: []string{}},
	}
}

func verifyFaults(
	ctx context.Context,
	fixture Fixture,
	home string,
	socket *websocket.Conn,
	send func(protocol.Frame, error),
	restart func(),
) {
	sendText := func(text string) {
		id := config.ID()
		send(protocol.NewFrame("sendMessage", id, message(fixture.ConversationID, id, text, nil)))
	}
	read := func() protocol.Frame {
		_, raw, err := socket.Read(ctx)
		must(err)
		var f protocol.Frame
		must(json.Unmarshal(raw, &f))
		if f.Type == "error" || f.Type == "messageRejected" {
			panic("fault scenario request was rejected")
		}
		return f
	}
	type turnState struct {
		TurnID string          `json:"turnId"`
		State  string          `json:"state"`
		Error  *protocol.Error `json:"error"`
	}
	// readTurn skips every other frame and returns the turn of the next turnUpdated event.
	readTurn := func() turnState {
		for {
			f := read()
			if f.Type != "inboxEvent" {
				continue
			}
			var value struct {
				Kind string    `json:"kind"`
				Turn turnState `json:"turn"`
			}
			must(json.Unmarshal(f.Data, &value))
			if value.Kind == "turnUpdated" {
				return value.Turn
			}
		}
	}
	readWorking := func() string {
		for {
			if v := readTurn(); v.State == "processing" {
				return v.TurnID
			}
		}
	}
	sendText("[fake] hang")
	running := readWorking()
	var group struct{ ConversationID string }
	must(post(ctx, fixture, "/api/v1/groups", map[string]any{
		"clientRequestId": config.ID(), "name": "Connector E2E", "memberIds": []string{fixture.AgentID},
	}, &group))
	groupRequest := config.ID()
	send(protocol.NewFrame("sendMessage", groupRequest,
		message(group.ConversationID, groupRequest, "[fake] reply CROSS_CONVERSATION_OK", []string{fixture.AgentID})))
	for !isReply(read(), fixture.AgentID, "CROSS_CONVERSATION_OK") {
	}
	// The server queues behind the running turn without a length limit.
	for i := 0; i < 7; i++ {
		sendText(fmt.Sprintf("[fake] reply QUEUED_%d", i))
	}
	queued := map[string]bool{}
	for len(queued) < 7 {
		if v := readTurn(); v.State == "queued" && v.TurnID != running {
			queued[v.TurnID] = true
		}
	}
	send(protocol.NewFrame("cancelTurn", config.ID(), protocol.CancelTurn{
		Locator: protocol.Locator{TurnType: "chat", ConversationID: fixture.ConversationID, TurnID: running}, Reason: "senderRequested",
	}))
	replied := map[string]bool{}
	confirmed := false
	for !confirmed || len(replied) < 7 {
		v := readTurn()
		confirmed = confirmed || v.TurnID == running && v.State == "cancelled"
		if v.State == "replied" && v.TurnID != running {
			replied[v.TurnID] = true
		}
	}
	before := lastContext(home, fixture.AgentID)
	sendText("[fake] hang")
	readWorking()
	var reset map[string]any
	must(
		post(
			ctx,
			fixture,
			"/api/v1/conversations/"+fixture.ConversationID+"/new-context",
			map[string]string{"clientRequestId": config.ID()},
			&reset,
		),
	)
	sendText("[fake] reply RESET_OK")
	for {
		f := read()
		if isReply(f, fixture.AgentID, "RESET_OK") {
			break
		}
	}
	if after := lastContext(home, fixture.AgentID); before == "" || after == "" || before == after {
		panic("context reset did not reach the connector")
	}
	sendText("[fake] hang")
	running = readWorking()
	restart()
	for {
		if v := readTurn(); v.TurnID == running && v.State == "failed" && v.Error != nil &&
			v.Error.Code == protocol.ErrorCodes["CONNECTOR_RESTARTED"] {
			break
		}
	}
	sendText("[fake] reply RESTART_OK")
	for !isReply(read(), fixture.AgentID, "RESTART_OK") {
	}
}

func isReply(frame protocol.Frame, agent, text string) bool {
	if frame.Type != "inboxEvent" {
		return false
	}
	var value struct {
		Kind    string `json:"kind"`
		Message struct {
			Sender  struct{ ID string }
			Content struct{ Text string }
		} `json:"message"`
	}
	must(json.Unmarshal(frame.Data, &value))
	return value.Kind == "messageCreated" &&
		value.Message.Sender.ID == agent && value.Message.Content.Text == text
}

func lastContext(home, agent string) string {
	data, err := os.ReadFile(filepath.Join(home, "agents", agent, "fake-inputs.jsonl"))
	must(err)
	lines := strings.Split(strings.TrimSpace(string(data)), "\n")
	var input struct{ ContextKey string }
	must(json.Unmarshal([]byte(lines[len(lines)-1]), &input))
	return input.ContextKey
}
func post(ctx context.Context, f Fixture, path string, value, result any) error {
	b, err := json.Marshal(value)
	if err != nil {
		return err
	}
	r, err := http.NewRequestWithContext(ctx, "POST", f.BaseURL+path, bytes.NewReader(b))
	if err != nil {
		return err
	}
	r.Header.Set("Content-Type", "application/json")
	r.Header.Set("Cookie", f.Cookie)
	base, err := url.Parse(f.BaseURL)
	if err != nil {
		return err
	}
	r.Header.Set("Origin", base.Scheme+"://"+base.Host)
	response, err := http.DefaultClient.Do(r)
	if err != nil {
		return err
	}
	defer response.Body.Close()
	var envelope struct {
		Code int
		Data json.RawMessage
	}
	if err = json.NewDecoder(response.Body).Decode(&envelope); err != nil {
		return err
	}
	if envelope.Code != 200 {
		return fmt.Errorf("HTTP operation rejected: %d", envelope.Code)
	}
	return json.Unmarshal(envelope.Data, result)
}
func must(err error) {
	if err != nil {
		panic(err)
	}
}
