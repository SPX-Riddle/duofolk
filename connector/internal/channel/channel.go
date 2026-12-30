// Package channel keeps the WebSocket connection to the instance alive.
package channel

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"math/rand/v2"
	"runtime"
	"sync"
	"time"

	"github.com/SPX-Riddle/duofolk/connector/internal/buildinfo"
	"github.com/SPX-Riddle/duofolk/connector/internal/config"
	"github.com/SPX-Riddle/duofolk/connector/internal/protocol"
	"github.com/coder/websocket"
)

// Handler receives what happens on the connection.
type Handler interface {
	Receive(protocol.Frame) error
	Welcome(protocol.Welcome)
	Reconnect()
	Disconnected(string)
	// ActiveTurns lists acknowledged turns without a result acknowledgement.
	ActiveTurns() []protocol.Locator
}
type outbound struct {
	socket *websocket.Conn
	frame  protocol.Frame
}

// Client keeps the WebSocket connection to the instance alive and sends frames over it.
type Client struct {
	outgoing       chan outbound
	API            API
	Runtime        string
	RuntimeVersion string
	Handler        Handler
	InstanceID     string
	mu             sync.Mutex
	socket         *websocket.Conn
	ready          bool
	pending        map[string]chan protocol.Frame
	readySince     time.Time
	writeMu        sync.Mutex
	PingInterval   time.Duration
	IdleTimeout    time.Duration
	Backoff        func(int, int) time.Duration
	// StableAfter resets reconnect backoff once a connection stayed ready this long.
	StableAfter time.Duration
	Upgrade     func()
	// Metadata, when set, adds the update setting and the installed skill to each hello, so a
	// reconnect after a skill update reports the new release.
	Metadata func(*protocol.ClientInfo)
	terminal bool
}

// New returns a Client for the runtime kind that talks to api.
func New(api API, kind, version string) *Client {
	return &Client{
		outgoing:       make(chan outbound, 256),
		API:            api,
		Runtime:        kind,
		RuntimeVersion: version,
		InstanceID:     config.ID(),
		pending:        map[string]chan protocol.Frame{},
		PingInterval:   30 * time.Second,
		IdleTimeout:    75 * time.Second,
		Backoff:        RetryDelay,
		StableAfter:    time.Minute,
	}
}

// RetryDelay returns how long to wait before reconnecting after the attempt-th failure.
func RetryDelay(attempt, closeCode int) time.Duration {
	if closeCode == 4010 {
		return time.Duration(rand.IntN(5001)) * time.Millisecond
	}
	// 0.5-1s first, doubling with jitter up to 60s.
	base := min(time.Second<<min(attempt, 6), 60*time.Second)
	return base/2 + time.Duration(rand.Int64N(int64(base/2)+1))
}

// Run connects and reconnects until ctx ends or the credential is rejected.
func (c *Client) Run(ctx context.Context) error {
	attempt := 0
	for ctx.Err() == nil {
		err := c.connect(ctx)
		if ctx.Err() != nil {
			return nil
		}
		c.mu.Lock()
		if !c.readySince.IsZero() && time.Since(c.readySince) >= c.StableAfter {
			attempt = 0
		}
		c.readySince = time.Time{}
		c.mu.Unlock()
		code := int(websocket.CloseStatus(err))
		var business *protocol.Error
		if errors.As(err, &business) {
			switch business.Name {
			case "ACCOUNT_BANNED":
				code = 4005
			case "USER_DEACTIVATED", "CREDENTIAL_INVALID", "AUTH_REQUIRED":
				code = 4003
			case "UPGRADE_REQUIRED":
				code = 4004
			}
		}
		reason := "disconnected"
		if code == 4002 {
			reason = "replaced"
		}
		if code == 4003 {
			reason = "deactivated"
		}
		if code == 4005 {
			reason = "banned"
		}
		if c.Handler != nil {
			c.Handler.Disconnected(reason)
		}
		if code == 4002 || code == 4003 || code == 4005 {
			c.mu.Lock()
			c.terminal = true
			c.mu.Unlock()
			return protocol.Fail("CREDENTIAL_INVALID", reason)
		}
		if code == 4004 && c.Upgrade != nil {
			c.Upgrade()
		}
		delay := c.Backoff(attempt, code)
		attempt++
		timer := time.NewTimer(delay)
		select {
		case <-ctx.Done():
			timer.Stop()
			return nil
		case <-timer.C:
		}
	}
	return nil
}
func (c *Client) connect(ctx context.Context) error {
	url, err := c.API.Ticket(ctx)
	if err != nil {
		return err
	}
	socket, _, err := websocket.Dial(ctx, url, &websocket.DialOptions{HTTPClient: c.API.Client()})
	if err != nil {
		return err
	}
	socket.SetReadLimit(protocol.MaxFrameBytes)
	c.mu.Lock()
	c.socket = socket
	c.ready = false
	c.mu.Unlock()
	defer func() {
		_ = socket.CloseNow()
		c.mu.Lock()
		if c.socket == socket {
			c.socket = nil
			c.ready = false
		}
		c.mu.Unlock()
	}()
	client := protocol.ClientInfo{Name: "duofolk-connector", Version: buildinfo.Version, OS: runtime.GOOS, Arch: runtime.GOARCH}
	if c.Metadata != nil {
		c.Metadata(&client)
	}
	hello, err := protocol.NewFrame("hello", "", protocol.ConnectorHello{
		Hello:       protocol.Hello{Protocol: protocol.Version, Client: client},
		Runtime:     protocol.RuntimeInfo{Kind: c.Runtime, Version: c.RuntimeVersion},
		InstanceID:  c.InstanceID,
		ActiveTurns: c.activeTurns(),
	})
	if err != nil {
		return err
	}
	if err = c.writeSocket(ctx, socket, hello); err != nil {
		return err
	}
	helloCtx, cancel := context.WithTimeout(ctx, 10*time.Second)
	_, b, err := socket.Read(helloCtx)
	cancel()
	if err != nil {
		return err
	}
	var frame protocol.Frame
	if err = json.Unmarshal(b, &frame); err != nil {
		return err
	}
	if frame.Type == "error" {
		failure, _ := protocol.Decode[protocol.Error](frame)
		for name, code := range protocol.ErrorCodes {
			if code == failure.Code {
				failure.Name = name
			}
		}
		return &failure
	}
	if frame.Type != "welcome" {
		return protocol.Fail("INVALID_MESSAGE", "expected welcome")
	}
	welcome, err := protocol.Decode[protocol.Welcome](frame)
	if err != nil || welcome.Protocol != protocol.Version {
		return protocol.Fail("UPGRADE_REQUIRED", "unsupported instance protocol")
	}
	c.mu.Lock()
	c.ready = true
	c.readySince = time.Now()
	c.mu.Unlock()
	if c.Handler != nil {
		c.Handler.Welcome(welcome)
		c.Handler.Reconnect()
	}
	live, cancel := context.WithCancel(ctx)
	defer cancel()
	go c.heartbeat(live, socket)
	writerDone := make(chan struct{})
	go func() { defer close(writerDone); c.writer(live, socket) }()
	defer func() { cancel(); <-writerDone }()
	for {
		readCtx, stop := context.WithTimeout(live, c.IdleTimeout)
		_, raw, err := socket.Read(readCtx)
		stop()
		if err != nil {
			return err
		}
		if len(raw) > protocol.MaxFrameBytes {
			return protocol.Fail("INVALID_MESSAGE", "oversized frame")
		}
		var f protocol.Frame
		if json.Unmarshal(raw, &f) != nil {
			return protocol.Fail("INVALID_MESSAGE", "invalid JSON frame")
		}
		if f.ReplyTo != "" {
			c.mu.Lock()
			reply := c.pending[f.ReplyTo]
			c.mu.Unlock()
			if reply != nil {
				select {
				case reply <- f:
				default:
				}
				continue
			}
		}
		if f.Type == "pong" {
			continue
		}
		if f.Type == "ping" {
			// A lost pong shows up as an idle timeout on the server, which reconnects.
			_ = protocol.Send(c, "pong", "", protocol.Pong{})
			continue
		}
		if c.Handler != nil {
			if err = c.Handler.Receive(f); err != nil {
				if f.ID != "" {
					failure := protocol.Fail("INVALID_MESSAGE", "invalid frame")
					errors.As(err, &failure)
					if reply, err := protocol.NewFrame("error", "", failure); err == nil {
						reply.ReplyTo = f.ID
						// The server retries a request that got no answer.
						_ = c.Send(reply)
					}
				}
			}
		}
	}
}
func (c *Client) heartbeat(ctx context.Context, socket *websocket.Conn) {
	ping := time.NewTicker(c.PingInterval)
	defer ping.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-ping.C:
			frame, err := protocol.NewFrame("ping", "", protocol.Ping{ActiveTurns: c.activeTurns()})
			if err != nil {
				return
			}
			// A failed write ends the connection, and the read loop reports it.
			_ = c.writeSocket(ctx, socket, frame)
		}
	}
}
func (c *Client) activeTurns() []protocol.Locator {
	if c.Handler == nil {
		return []protocol.Locator{}
	}
	return c.Handler.ActiveTurns()
}

// Send queues frame on the current connection; it fails while offline or when the queue is full.
func (c *Client) Send(frame protocol.Frame) error {
	c.mu.Lock()
	socket, ready := c.socket, c.ready
	c.mu.Unlock()
	if socket == nil || !ready {
		return errors.New("connector is offline")
	}
	select {
	case c.outgoing <- outbound{socket: socket, frame: frame}:
		return nil
	default:
		return errors.New("connector output queue is full")
	}
}
func (c *Client) writeSocket(ctx context.Context, socket *websocket.Conn, frame protocol.Frame) error {
	b, err := json.Marshal(frame)
	if err != nil {
		return err
	}
	if len(b) > protocol.MaxFrameBytes {
		return protocol.Fail("MESSAGE_TOO_LONG", "serialized frame exceeds limit")
	}
	c.writeMu.Lock()
	defer c.writeMu.Unlock()
	return socket.Write(ctx, websocket.MessageText, b)
}

// Request sends a frame and waits for the reply that refers to it.
func (c *Client) Request(ctx context.Context, kind string, data any) (protocol.Frame, error) {
	id := config.ID()
	ch := make(chan protocol.Frame, 1)
	c.mu.Lock()
	c.pending[id] = ch
	c.mu.Unlock()
	defer func() { c.mu.Lock(); delete(c.pending, id); c.mu.Unlock() }()
	if err := protocol.Send(c, kind, id, data); err != nil {
		return protocol.Frame{}, err
	}
	select {
	case f := <-ch:
		if f.Type == "error" {
			e, err := protocol.Decode[protocol.Error](f)
			if err != nil {
				return f, err
			}
			return f, &e
		}
		return f, nil
	case <-ctx.Done():
		return protocol.Frame{}, ctx.Err()
	}
}

// Close ends the current connection; Run reconnects unless ctx has ended.
func (c *Client) Close() error {
	c.mu.Lock()
	socket := c.socket
	c.mu.Unlock()
	if socket != nil {
		return socket.Close(websocket.StatusGoingAway, "connector stopping")
	}
	return nil
}

// Online reports whether the handshake finished.
func (c *Client) Online() bool   { c.mu.Lock(); defer c.mu.Unlock(); return c.ready }
func (c *Client) String() string { return fmt.Sprintf("connector %s", c.Runtime) }

func (c *Client) writer(ctx context.Context, socket *websocket.Conn) {
	for {
		select {
		case <-ctx.Done():
			return
		case item := <-c.outgoing:
			if item.socket != socket {
				continue
			}
			writeCtx, cancel := context.WithTimeout(ctx, 5*time.Second)
			err := c.writeSocket(writeCtx, socket, item.frame)
			cancel()
			if err != nil {
				_ = socket.CloseNow()
				return
			}
		}
	}
}
