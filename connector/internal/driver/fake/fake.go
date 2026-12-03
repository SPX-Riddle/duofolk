//go:build duofolk_fake

// Package fake is a scripted runtime for tests: it answers from the message text and never starts a process.
package fake

import (
	"context"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/SPX-Riddle/duofolk/connector/internal/driver"
	"github.com/SPX-Riddle/duofolk/connector/internal/protocol"
)

// Driver is the fake runtime; Root is the directory where sessions keep their files.
type Driver struct {
	Root string
	mu   sync.Mutex
}

// Start returns fixed runtime information.
func (d *Driver) Start(context.Context) (driver.Info, error) {
	return driver.Info{Version: "1", Model: "fake", LoggedIn: true}, nil
}

// OpenSession returns a session for key.
func (d *Driver) OpenSession(_ context.Context, key, mode string) (driver.Session, error) {
	return &Session{driver: d, key: key, mode: mode}, nil
}

// Stop does nothing.
func (d *Driver) Stop(context.Context) error { return nil }

// Discard does nothing; fake sessions hold no state.
func (d *Driver) Discard(string) error { return nil }

// Session runs the turns of one context.
type Session struct {
	driver    *Driver
	key, mode string
	mu        sync.Mutex
	cancel    context.CancelFunc
}

// Run answers according to the "[fake]" commands in the message.
func (s *Session) Run(ctx context.Context, input driver.Input, events chan<- driver.Event) (driver.Outcome, error) {
	ctx, cancel := context.WithCancel(ctx)
	defer cancel()
	s.mu.Lock()
	s.cancel = cancel
	s.mu.Unlock()
	s.driver.mu.Lock()
	if err := os.MkdirAll(s.driver.Root, 0700); err != nil {
		s.driver.mu.Unlock()
		return driver.Outcome{}, err
	}
	f, err := os.OpenFile(filepath.Join(s.driver.Root, "fake-inputs.jsonl"), os.O_CREATE|os.O_WRONLY|os.O_APPEND, 0600)
	if err == nil {
		err = json.NewEncoder(f).
			Encode(map[string]string{"contextKey": s.key, "message": input.Message, "mode": s.mode})
		_ = f.Close()
	}
	s.driver.mu.Unlock()
	if err != nil {
		return driver.Outcome{}, err
	}
	out := driver.Outcome{Model: "fake"}
	delay := time.Duration(0)
	current := input.Message
	if i := strings.LastIndex(current, "## Current message"); i >= 0 {
		current = current[i:]
	}
	hasReply := false
	for _, line := range strings.Split(current, "\n") {
		if !strings.HasPrefix(line, "> ") {
			continue
		}
		line = strings.TrimPrefix(line, "> ")
		if !strings.HasPrefix(line, "[fake] ") {
			if !hasReply {
				out.Text += line + "\n"
			}
			continue
		}
		instruction := strings.TrimPrefix(line, "[fake] ")
		cmd, arg, _ := strings.Cut(instruction, " ")
		if delay > 0 {
			timer := time.NewTimer(delay)
			select {
			case <-ctx.Done():
				timer.Stop()
				return out, ctx.Err()
			case <-timer.C:
			}
		}
		switch cmd {
		case "delay":
			delay, err = time.ParseDuration(arg)
			if err != nil {
				return out, err
			}
		case "reply":
			out.Text = arg
			hasReply = true
		case "noreply":
			out.Text = "NO_REPLY"
			hasReply = true
		case "reasoning", "text", "tool":
			kind := driver.Reasoning
			if cmd == "text" {
				kind = driver.Text
			}
			if cmd == "tool" {
				kind = driver.Tool
			}
			select {
			case events <- driver.Event{Kind: kind, Text: arg + "\n"}:
			case <-ctx.Done():
				return out, ctx.Err()
			}
		case "hang":
			<-ctx.Done()
			return out, ctx.Err()
		case "crash":
			return out, protocol.Fail("RUNTIME_CRASHED", "fake process crash")
		case "fail":
			return out, protocol.Fail(arg, "fake requested failure")
		case "attach":
			name, size, _ := strings.Cut(arg, " ")
			n, e := strconv.Atoi(size)
			if e != nil || n < 0 || n > protocol.MaxFileBytes+1 {
				return out, fmt.Errorf("invalid fake attachment size")
			}
			path := filepath.Join(s.driver.Root, filepath.Base(name))
			if e = os.WriteFile(path, make([]byte, n), 0600); e != nil {
				return out, e
			}
			out.Text += "\nATTACH: " + path
		case "toolstart", "toolend":
			phase := driver.ToolStart
			if cmd == "toolend" {
				phase = driver.ToolEnd
			}
			select {
			case events <- driver.Event{Kind: driver.Tool, Phase: phase}:
			case <-ctx.Done():
				return out, ctx.Err()
			}
		case "ignore-cancel":
			select {
			case <-time.After(100 * time.Millisecond):
			case <-ctx.Done():
				time.Sleep(100 * time.Millisecond)
			}
		}
	}
	return out, nil
}

// Cancel stops the running turn.
func (s *Session) Cancel(context.Context) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.cancel != nil {
		s.cancel()
	}
	return nil
}
