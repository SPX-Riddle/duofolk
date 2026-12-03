// Package rpc talks JSON-RPC style messages to a runtime process.
package rpc

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"sync"
	"sync/atomic"

	"github.com/SPX-Riddle/duofolk/connector/internal/process"
)

// Message is a JSON-RPC style message, a request, a notification or a response.
type Message struct {
	JSONRPC string          `json:"jsonrpc,omitempty"`
	ID      json.RawMessage `json:"id,omitempty"`
	Method  string          `json:"method,omitempty"`
	Params  json.RawMessage `json:"params,omitempty"`
	Result  json.RawMessage `json:"result,omitempty"`
	Error   *Error          `json:"error,omitempty"`
}

// Error is an error object of a response.
type Error struct {
	Code    int             `json:"code"`
	Message string          `json:"message"`
	Data    json.RawMessage `json:"data,omitempty"`
}

func (e *Error) Error() string { return fmt.Sprintf("RPC error %d: %s", e.Code, e.Message) }

// Client sends requests to a runtime process and routes what it writes back.
type Client struct {
	process  *process.Process
	mu       sync.Mutex
	next     atomic.Uint64
	pending  map[string]chan Message
	handlers map[string]func(Message)
	requests func(Message)
	JSONRPC  bool
}

// New starts reading the output of p; jsonrpc adds the "jsonrpc" field to outgoing messages.
func New(p *process.Process, jsonrpc bool) *Client {
	c := &Client{process: p, pending: map[string]chan Message{}, handlers: map[string]func(Message){}, JSONRPC: jsonrpc}
	go c.read()
	return c
}

// Handle registers handler under key to receive every notification; a nil handler removes it.
func (c *Client) Handle(key string, handler func(Message)) {
	c.mu.Lock()
	defer c.mu.Unlock()
	if handler == nil {
		delete(c.handlers, key)
	} else {
		c.handlers[key] = handler
	}
}
func (c *Client) read() {
	for line := range c.process.Lines {
		var msg Message
		if json.Unmarshal(line, &msg) != nil {
			continue
		}
		c.mu.Lock()
		pending := c.pending[string(msg.ID)]
		requestHandler := c.requests
		handlers := make([]func(Message), 0, len(c.handlers))
		for _, h := range c.handlers {
			handlers = append(handlers, h)
		}
		c.mu.Unlock()
		if len(msg.ID) > 0 && msg.Method == "" {
			if pending != nil {
				select {
				case pending <- msg:
				default:
				}
			}
			continue
		}
		if len(msg.ID) > 0 && msg.Method != "" {
			if requestHandler != nil {
				requestHandler(msg)
			} else {
				_ = c.Respond(msg, nil, &Error{Code: -32601, Message: "Unsupported method"})
			}
			continue
		}
		for _, h := range handlers {
			h(msg)
		}
	}
}

// Send writes msg to the process.
func (c *Client) Send(msg Message) error {
	if c.JSONRPC {
		msg.JSONRPC = "2.0"
	}
	b, err := json.Marshal(msg)
	if err != nil {
		return err
	}
	return c.process.Write(b)
}

// Notify sends a notification, which has no response.
func (c *Client) Notify(method string, params any) error {
	b, err := json.Marshal(params)
	if err != nil {
		return err
	}
	return c.Send(Message{Method: method, Params: b})
}

// Call sends a request, waits for its response and decodes the result into result.
func (c *Client) Call(ctx context.Context, method string, params any, result any) error {
	id := fmt.Sprint(c.next.Add(1))
	ch := make(chan Message, 1)
	c.mu.Lock()
	c.pending[id] = ch
	c.mu.Unlock()
	defer func() { c.mu.Lock(); delete(c.pending, id); c.mu.Unlock() }()
	b, err := json.Marshal(params)
	if err != nil {
		return err
	}
	if err = c.Send(Message{ID: json.RawMessage(id), Method: method, Params: b}); err != nil {
		return err
	}
	select {
	case msg := <-ch:
		if msg.Error != nil {
			return msg.Error
		}
		if result != nil {
			return json.Unmarshal(msg.Result, result)
		}
		return nil
	case <-ctx.Done():
		return ctx.Err()
	case <-c.process.Done:
		return errors.New("runtime process exited")
	}
}

// Respond answers a request of the runtime with result, or with failure if it is set.
func (c *Client) Respond(request Message, result any, failure *Error) error {
	b, err := json.Marshal(result)
	if err != nil {
		return err
	}
	return c.Send(Message{ID: request.ID, Result: b, Error: failure})
}

// Close ends the process.
func (c *Client) Close() error { return c.process.Close() }

// Done is closed when the process has ended.
func (c *Client) Done() <-chan struct{} { return c.process.Done }

// SetRequests sets the function that receives requests from the runtime.
func (c *Client) SetRequests(handler func(Message)) {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.requests = handler
}
