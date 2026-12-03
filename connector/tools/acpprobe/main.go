// Command acpprobe starts an ACP agent, runs initialize and one session/new in a temporary
// directory, prints what the agent negotiated and exits. It sends no prompt, so it calls no model.
//
// Usage: go run ./tools/acpprobe [-timeout 60s] -- <command> [args...]
package main

import (
	"context"
	"encoding/json"
	"flag"
	"fmt"
	"os"
	"sync"
	"time"

	"github.com/SPX-Riddle/duofolk/connector/internal/buildinfo"
	"github.com/SPX-Riddle/duofolk/connector/internal/process"
	"github.com/SPX-Riddle/duofolk/connector/internal/rpc"
)

type report struct {
	Initialize json.RawMessage `json:"initialize"`
	Session    json.RawMessage `json:"session,omitempty"`
	Requests   []string        `json:"requests,omitempty"`
	Error      string          `json:"error,omitempty"`
}

func main() {
	timeout := flag.Duration("timeout", time.Minute, "limit for the whole probe")
	flag.Usage = func() {
		fmt.Fprintln(os.Stderr, "usage: acpprobe [-timeout 60s] -- <command> [args...]")
		flag.PrintDefaults()
	}
	flag.Parse()
	if flag.NArg() == 0 {
		flag.Usage()
		os.Exit(2)
	}
	ctx, cancel := context.WithTimeout(context.Background(), *timeout)
	r, err := probe(ctx, flag.Arg(0), flag.Args()[1:])
	cancel()
	if err != nil {
		r.Error = err.Error()
	}
	b, _ := json.MarshalIndent(r, "", "  ")
	fmt.Println(string(b))
	if err != nil {
		os.Exit(1)
	}
}

func probe(ctx context.Context, command string, args []string) (r report, err error) {
	workdir, err := os.MkdirTemp("", "duofolk-acpprobe-*")
	if err != nil {
		return r, err
	}
	defer os.RemoveAll(workdir)
	p, err := process.Start(context.Background(), command, args, os.Environ(), workdir, os.Stderr)
	if err != nil {
		return r, err
	}
	client := rpc.New(p, true)
	defer func() { _ = client.Close() }()
	var mu sync.Mutex
	var requests []string
	defer func() {
		mu.Lock()
		r.Requests = append(r.Requests, requests...)
		mu.Unlock()
	}()
	// The probe offers no client capabilities, so every request the agent sends is refused; the
	// methods are listed because a blocking extension request needs a profile entry.
	client.SetRequests(func(request rpc.Message) {
		mu.Lock()
		requests = append(requests, request.Method)
		mu.Unlock()
		_ = client.Respond(request, nil, &rpc.Error{Code: -32601, Message: "Method not found"})
	})
	err = client.Call(
		ctx,
		"initialize",
		map[string]any{
			"protocolVersion":    1,
			"clientInfo":         map[string]string{"name": "duofolk-acpprobe", "version": buildinfo.Version},
			"clientCapabilities": map[string]any{"fs": map[string]bool{"readTextFile": false, "writeTextFile": false}, "terminal": false},
		},
		&r.Initialize,
	)
	if err != nil {
		return r, fmt.Errorf("initialize: %w", err)
	}
	err = client.Call(ctx, "session/new", map[string]any{"cwd": workdir, "mcpServers": []any{}}, &r.Session)
	if err != nil {
		return r, fmt.Errorf("session/new: %w", err)
	}
	return r, nil
}
