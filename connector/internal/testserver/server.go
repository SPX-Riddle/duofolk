// Package testserver implements the connector wire contract for deterministic integration tests.
package testserver

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"time"

	"github.com/SPX-Riddle/duofolk/connector/internal/protocol"
	"github.com/coder/websocket"
)

// Server is a fake instance for tests.
type Server struct {
	HTTP        *httptest.Server
	Prefix      string
	Connections chan *Peer
	mu          sync.Mutex
	peers       []*Peer
}

// Peer is one connection to the fake instance.
type Peer struct {
	Socket *websocket.Conn
	Hello  protocol.Frame
	Frames chan protocol.Frame
	Pings  chan protocol.Frame
	Done   chan struct{}
	ctx    context.Context
}

// New starts a fake instance that serves under prefix.
func New(prefix string) *Server {
	s := &Server{Prefix: prefix, Connections: make(chan *Peer, 32)}
	s.HTTP = httptest.NewServer(http.HandlerFunc(s.serve))
	return s
}

// BaseURL returns the URL clients use to reach the server.
func (s *Server) BaseURL() string { return s.HTTP.URL + s.Prefix }

// Close closes all connections and stops the server.
func (s *Server) Close() {
	s.mu.Lock()
	for _, p := range s.peers {
		_ = p.Socket.CloseNow()
	}
	s.mu.Unlock()
	s.HTTP.Close()
}
func (s *Server) serve(w http.ResponseWriter, r *http.Request) {
	if r.URL.Path == s.Prefix+"/api/v1/ws-tickets" {
		_ = json.NewEncoder(w).
			Encode(map[string]any{"code": 200, "data": map[string]string{"url": "ws" + strings.TrimPrefix(s.HTTP.URL, "http") + s.Prefix + "/ws"}})
		return
	}
	if r.URL.Path != s.Prefix+"/ws" {
		http.NotFound(w, r)
		return
	}
	socket, err := websocket.Accept(w, r, nil)
	if err != nil {
		return
	}
	defer func() { _ = socket.CloseNow() }()
	ctx := context.Background()
	p := &Peer{
		Socket: socket,
		Frames: make(chan protocol.Frame, 128),
		Pings:  make(chan protocol.Frame, 16),
		Done:   make(chan struct{}),
		ctx:    ctx,
	}
	defer close(p.Done)
	_, raw, err := socket.Read(ctx)
	if err != nil {
		return
	}
	if json.Unmarshal(raw, &p.Hello) != nil || p.Hello.Type != "hello" {
		return
	}
	welcome := protocol.Welcome{Protocol: protocol.Version, ConnectionID: "test-connection", RunModeCeiling: "full"}
	welcome.Time.ServerTime = protocol.UTC(time.Now())
	welcome.Time.DisplayTimeZone = "Asia/Shanghai"
	if protocol.Send(p, "welcome", "", welcome) != nil {
		return
	}
	s.mu.Lock()
	s.peers = append(s.peers, p)
	s.mu.Unlock()
	s.Connections <- p
	for {
		_, raw, err := socket.Read(ctx)
		if err != nil {
			return
		}
		var f protocol.Frame
		if json.Unmarshal(raw, &f) != nil {
			return
		}
		if f.Type == "ping" {
			select {
			case p.Pings <- f:
			default:
			}
			_ = protocol.Send(p, "pong", "", protocol.Pong{})
			continue
		}
		select {
		case p.Frames <- f:
		default:
			return
		}
	}
}

// Send writes f to the connection.
func (p *Peer) Send(f protocol.Frame) error {
	b, err := json.Marshal(f)
	if err != nil {
		return err
	}
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()
	return p.Socket.Write(ctx, websocket.MessageText, b)
}

// Close ends the connection with code.
func (p *Peer) Close(code int) error { return p.Socket.Close(websocket.StatusCode(code), "test close") }
