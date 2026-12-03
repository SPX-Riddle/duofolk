package channel

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"strings"
	"time"

	"github.com/SPX-Riddle/duofolk/connector/internal/protocol"
)

// API calls the HTTP API of an instance with the Agent token.
type API struct {
	BaseURL string
	Token   string
	HTTP    *http.Client
}

// Client returns HTTP, or a client with a 30-second timeout that never follows redirects.
func (a API) Client() *http.Client {
	if a.HTTP != nil {
		return a.HTTP
	}
	return &http.Client{
		Timeout:       30 * time.Second,
		CheckRedirect: func(req *http.Request, via []*http.Request) error { return http.ErrUseLastResponse },
	}
}

// Post sends body as JSON to path and decodes the data of the response into result.
func (a API) Post(ctx context.Context, path string, body, result any) error {
	b, err := json.Marshal(body)
	if err != nil {
		return err
	}
	req, err := http.NewRequestWithContext(ctx, "POST", strings.TrimRight(a.BaseURL, "/")+path, bytes.NewReader(b))
	if err != nil {
		return err
	}
	req.Header.Set("Content-Type", "application/json")
	if a.Token != "" {
		req.Header.Set("Authorization", "Bearer "+a.Token)
	}
	res, err := a.Client().Do(req)
	if err != nil {
		return protocol.Fail("UNAVAILABLE", "instance request failed")
	}
	defer res.Body.Close()
	data, err := io.ReadAll(io.LimitReader(res.Body, protocol.MaxFrameBytes+1))
	if err != nil || len(data) > protocol.MaxFrameBytes {
		return protocol.Fail("INVALID_MESSAGE", "instance response exceeds limit")
	}
	var envelope struct {
		Code    int             `json:"code"`
		Message string          `json:"message"`
		Data    json.RawMessage `json:"data"`
	}
	if err = json.Unmarshal(data, &envelope); err != nil {
		return protocol.Fail("UNAVAILABLE", "instance returned an invalid response")
	}
	if envelope.Code != 200 {
		name := "UNAVAILABLE"
		for n, c := range protocol.ErrorCodes {
			if c == envelope.Code {
				name = n
				break
			}
		}
		return &protocol.Error{Code: envelope.Code, Name: name, Message: envelope.Message}
	}
	if result != nil {
		return json.Unmarshal(envelope.Data, result)
	}
	return nil
}

// Ticket requests a WebSocket URL for the Agent.
func (a API) Ticket(ctx context.Context) (string, error) {
	var response struct {
		URL string `json:"url"`
	}
	if err := a.Post(ctx, "/api/v1/ws-tickets", map[string]string{"channel": "agent"}, &response); err != nil {
		return "", err
	}
	u, err := url.Parse(response.URL)
	base, e := url.Parse(a.BaseURL)
	if err != nil || e != nil || u.Host == "" || (u.Scheme != "ws" && u.Scheme != "wss") || base.Scheme == "https" && u.Scheme != "wss" {
		return "", fmt.Errorf("invalid ticket WebSocket URL")
	}
	return response.URL, nil
}
