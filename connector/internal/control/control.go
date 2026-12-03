// Package control exposes a private, current-user-only local control transport.
package control

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"net"
	"net/http"
	"time"
)

// Request is a command the CLI sends to the running service.
type Request struct {
	Action  string          `json:"action"`
	AgentID string          `json:"agentId,omitempty"`
	Payload json.RawMessage `json:"payload,omitempty"`
}

// Response is the service reply to a Request.
type Response struct {
	Data  json.RawMessage `json:"data,omitempty"`
	Error string          `json:"error,omitempty"`
}

// Handler runs one Request inside the service.
type Handler func(context.Context, Request) (any, error)

// Listen opens the service control endpoint under home.
func Listen(home string) (net.Listener, error) { return listen(home) }

// Serve answers control requests with handle until ctx ends.
func Serve(ctx context.Context, home string, handle Handler) error {
	listener, err := listen(home)
	if err != nil {
		return err
	}
	defer func() { _ = listener.Close() }()
	return ServeListener(ctx, listener, handle)
}

// ServeListener answers control requests on listener with handle until ctx ends.
func ServeListener(ctx context.Context, listener net.Listener, handle Handler) error {
	server := &http.Server{
		ReadHeaderTimeout: 5 * time.Second,
		ReadTimeout:       10 * time.Second,
		WriteTimeout:      30 * time.Second,
		Handler: http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			if r.Method != "POST" || r.URL.Path != "/control" {
				http.NotFound(w, r)
				return
			}
			var request Request
			if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 64<<10)).Decode(&request); err != nil {
				http.Error(w, "invalid request", 400)
				return
			}
			value, err := handle(r.Context(), request)
			response := Response{}
			if err != nil {
				response.Error = err.Error()
			} else {
				response.Data, err = json.Marshal(value)
				if err != nil {
					response.Error = "cannot encode response"
				}
			}
			w.Header().Set("Content-Type", "application/json")
			_ = json.NewEncoder(w).Encode(response)
		}),
	}
	stopped := make(chan struct{})
	defer close(stopped)
	go func() {
		select {
		case <-ctx.Done():
			_ = server.Close()
		case <-stopped:
		}
	}()
	err := server.Serve(listener)
	if err == http.ErrServerClosed {
		return nil
	}
	return err
}

// Call sends request to the running service and decodes its reply into result.
func Call(ctx context.Context, home string, request Request, result any) error {
	transport := &http.Transport{DialContext: func(ctx context.Context, _, _ string) (net.Conn, error) { return dial(ctx, home) }}
	defer transport.CloseIdleConnections()
	b, err := json.Marshal(request)
	if err != nil {
		return err
	}
	reader := bytes.NewReader(b)
	req, err := http.NewRequestWithContext(ctx, "POST", "http://local/control", reader)
	if err != nil {
		return err
	}
	response, err := (&http.Client{Transport: transport, Timeout: 30 * time.Second}).Do(req)
	if err != nil {
		return fmt.Errorf("connector service is unavailable; run duofolk service start")
	}
	defer response.Body.Close()
	var envelope Response
	if err = json.NewDecoder(response.Body).Decode(&envelope); err != nil {
		return err
	}
	if envelope.Error != "" {
		return fmt.Errorf("%s", envelope.Error)
	}
	if result != nil {
		return json.Unmarshal(envelope.Data, result)
	}
	return nil
}
