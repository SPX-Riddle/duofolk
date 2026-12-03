//go:build duofolk_fake

// Command loadgen drives prepared test accounts; it does not create accounts or bypass instance limits.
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
	"os/signal"
	"sort"
	"sync"
	"sync/atomic"
	"time"

	"github.com/SPX-Riddle/duofolk/connector/internal/channel"
	"github.com/SPX-Riddle/duofolk/connector/internal/config"
	"github.com/SPX-Riddle/duofolk/connector/internal/driver/fake"
	"github.com/SPX-Riddle/duofolk/connector/internal/engine"
	"github.com/SPX-Riddle/duofolk/connector/internal/protocol"
	"github.com/coder/websocket"
)

type input struct {
	BaseURL  string
	Agents   []struct{ ID, Token string }
	Browsers []struct{ Cookie, ConversationID string }
	Skill    []struct{ Token, ConversationID string }
}
type metrics struct {
	sent, accepted, pushed, failures, results, interrupted atomic.Int64
	mu                                                     sync.Mutex
	latencies                                              []float64
}

func (m *metrics) sample(t time.Time) {
	m.mu.Lock()
	defer m.mu.Unlock()
	m.latencies = append(m.latencies, float64(time.Since(t).Microseconds())/1000)
}

func (m *metrics) failedRequest(ctx context.Context) {
	if ctx.Err() != nil {
		m.interrupted.Add(1)
	} else {
		m.failures.Add(1)
	}
}
func main() {
	fixture := flag.String("fixture", "", "private prepared-account JSON")
	duration := flag.Duration("duration", time.Minute, "load duration")
	interval := flag.Duration("interval", time.Second, "message interval per sender")
	flag.Parse()
	if *interval <= 0 || *duration <= 0 {
		panic("durations must be positive")
	}
	b, err := os.ReadFile(*fixture)
	must(err)
	var in input
	must(json.Unmarshal(b, &in))
	_, err = config.ValidateURL(in.BaseURL)
	must(err)
	parent, stop := signal.NotifyContext(context.Background(), os.Interrupt)
	defer stop()
	ctx, cancel := context.WithTimeout(parent, *duration)
	defer cancel()
	root, err := os.MkdirTemp("", "duofolk-load-*")
	must(err)
	defer os.RemoveAll(root)
	m := &metrics{}
	var wg sync.WaitGroup
	start := time.Now()
	for _, a := range in.Agents {
		wg.Add(1)
		go func(id, token string) {
			defer wg.Done()
			c := channel.New(channel.API{BaseURL: in.BaseURL, Token: token}, "codex", "0.158.0")
			d := &fake.Driver{Root: root + "/" + id}
			e := engine.New(ctx, d, c, nil, engine.Options{Agent: config.Agent{ID: id, Runtime: "codex"}})
			defer e.Close()
			defer func() { _ = c.Close() }()
			c.Handler = &countHandler{Engine: e, metrics: m}
			if err := c.Run(ctx); err != nil && ctx.Err() == nil {
				m.failures.Add(1)
			}
		}(a.ID, a.Token)
	}
	for _, browser := range in.Browsers {
		wg.Add(1)
		go func(cookie, conversation string) {
			defer wg.Done()
			if err := web(ctx, in.BaseURL, cookie, conversation, *interval, m); err != nil && ctx.Err() == nil {
				m.failures.Add(1)
			}
		}(browser.Cookie, browser.ConversationID)
	}
	for _, sender := range in.Skill {
		wg.Add(1)
		go func(token, conversation string) {
			defer wg.Done()
			ticker := time.NewTicker(*interval)
			defer ticker.Stop()
			api := channel.API{BaseURL: in.BaseURL, Token: token}
			for {
				select {
				case <-ctx.Done():
					return
				case <-ticker.C:
					begin := time.Now()
					m.sent.Add(1)
					err := api.Post(
						ctx,
						"/api/v1/conversations/"+conversation+"/messages",
						map[string]any{"clientRequestId": config.ID(), "requestCreatedAt": protocol.UTC(time.Now()), "content": content()},
						nil,
					)
					if err != nil {
						m.failedRequest(ctx)
					} else {
						m.accepted.Add(1)
						m.sample(begin)
					}
				}
			}
		}(sender.Token, sender.ConversationID)
	}
	wg.Wait()
	m.mu.Lock()
	sort.Float64s(m.latencies)
	percentile := func(q float64) float64 {
		if len(m.latencies) == 0 {
			return 0
		}
		return m.latencies[min(len(m.latencies)-1, int(float64(len(m.latencies))*q))]
	}
	report := map[string]any{
		"seconds":                time.Since(start).Seconds(),
		"agentConnections":       len(in.Agents),
		"browserConnections":     len(in.Browsers),
		"sent":                   m.sent.Load(),
		"accepted":               m.accepted.Load(),
		"pushes":                 m.pushed.Load(),
		"failures":               m.failures.Load(),
		"interruptedAtStop":      m.interrupted.Load(),
		"resultAcknowledgements": m.results.Load(),
		"acceptLatencyMs":        map[string]float64{"p50": percentile(.50), "p95": percentile(.95), "p99": percentile(.99)},
		"resourceMetrics":        "Collect container memory and server queue/drop metrics separately during this run.",
	}
	m.mu.Unlock()
	_ = json.NewEncoder(os.Stdout).Encode(report)
}

type countHandler struct {
	*engine.Engine
	metrics *metrics
}

func (h *countHandler) Receive(f protocol.Frame) error {
	if f.Type == "resultAck" {
		h.metrics.results.Add(1)
	}
	return h.Engine.Receive(f)
}
func content() protocol.MessageContent {
	return protocol.MessageContent{Format: "markdown", Text: "[fake] reply LOAD_OK", Mentions: []string{}, AttachmentIDs: []string{}}
}
func web(ctx context.Context, base, cookie, conversation string, interval time.Duration, m *metrics) error {
	b, _ := json.Marshal(map[string]string{"channel": "web"})
	r, err := http.NewRequestWithContext(ctx, "POST", base+"/api/v1/ws-tickets", bytes.NewReader(b))
	if err != nil {
		return err
	}
	u, err := url.Parse(base)
	if err != nil {
		return err
	}
	r.Header.Set("Origin", u.Scheme+"://"+u.Host)
	r.Header.Set("Cookie", cookie)
	r.Header.Set("Content-Type", "application/json")
	response, err := http.DefaultClient.Do(r)
	if err != nil {
		return err
	}
	var ticket struct {
		Code int
		Data struct{ URL string }
	}
	err = json.NewDecoder(response.Body).Decode(&ticket)
	response.Body.Close()
	if err != nil || ticket.Code != 200 {
		return fmt.Errorf("ticket rejected")
	}
	socket, _, err := websocket.Dial(ctx, ticket.Data.URL, nil)
	if err != nil {
		return err
	}
	defer func() { _ = socket.CloseNow() }()
	send := func(f protocol.Frame, err error) error {
		if err != nil {
			return err
		}
		b, err := json.Marshal(f)
		if err != nil {
			return err
		}
		return socket.Write(ctx, websocket.MessageText, b)
	}
	client := protocol.ClientInfo{Name: "duofolk-loadgen", Version: "0.1.0"}
	if err = send(protocol.NewFrame("hello", "", protocol.Hello{Protocol: protocol.Version, Client: client})); err != nil {
		return err
	}
	_, raw, err := socket.Read(ctx)
	if err != nil {
		return err
	}
	var welcome protocol.Frame
	if json.Unmarshal(raw, &welcome) != nil || welcome.Type != "welcome" {
		return fmt.Errorf("web handshake rejected")
	}
	var mu sync.Mutex
	pending := map[string]time.Time{}
	live, cancel := context.WithCancel(ctx)
	defer cancel()
	go func() {
		ticker := time.NewTicker(interval)
		defer ticker.Stop()
		for {
			select {
			case <-live.Done():
				return
			case <-ticker.C:
				id := config.ID()
				mu.Lock()
				pending[id] = time.Now()
				for key, started := range pending {
					if time.Since(started) > 30*time.Second {
						delete(pending, key)
						m.failures.Add(1)
					}
				}
				mu.Unlock()
				m.sent.Add(1)
				if send(protocol.NewFrame("sendMessage", id, protocol.SendMessage{
					ConversationID: conversation, ClientRequestID: id, RequestCreatedAt: protocol.UTC(time.Now()), Content: content(),
				})) != nil {
					return
				}
			}
		}
	}()
	for {
		_, raw, err = socket.Read(ctx)
		if err != nil {
			return err
		}
		var f protocol.Frame
		if json.Unmarshal(raw, &f) != nil {
			return fmt.Errorf("invalid server frame")
		}
		switch f.Type {
		case "messageAccepted":
			m.accepted.Add(1)
			mu.Lock()
			begin, ok := pending[f.ReplyTo]
			delete(pending, f.ReplyTo)
			mu.Unlock()
			if ok {
				m.sample(begin)
			}
		case "messageCreated", "messageUpdated":
			m.pushed.Add(1)
		case "error", "messageRejected":
			m.failures.Add(1)
		case "ping":
			_ = send(protocol.NewFrame("pong", "", protocol.Pong{}))
		}
	}
}
func must(err error) {
	if err != nil {
		panic(err)
	}
}
