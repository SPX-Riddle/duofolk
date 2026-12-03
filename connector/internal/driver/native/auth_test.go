package native

import (
	"context"
	"encoding/json"
	"errors"
	"testing"

	"github.com/SPX-Riddle/duofolk/connector/internal/protocol"
)

type accountReplay struct {
	codexRPC
	response string
	err      error
}

func (r accountReplay) Call(_ context.Context, method string, params, response any) error {
	if method != "account/read" || params.(map[string]bool)["refreshToken"] {
		return errors.New("unexpected account request")
	}
	if r.err != nil {
		return r.err
	}
	return json.Unmarshal([]byte(r.response), response)
}

func TestCodexAuthenticationRespectsProviderRequirement(t *testing.T) {
	for _, item := range []struct {
		name, response string
		allowed        bool
	}{
		{"custom provider without OpenAI account", `{"account":null,"requiresOpenaiAuth":false}`, true},
		{"authenticated OpenAI provider", `{"account":{"type":"apiKey"},"requiresOpenaiAuth":true}`, true},
		{"OpenAI login required", `{"account":null,"requiresOpenaiAuth":true}`, false},
		{"missing requirement is not permission", `{"account":null}`, false},
		{"null requirement is not permission", `{"account":null,"requiresOpenaiAuth":null}`, false},
	} {
		t.Run(item.name, func(t *testing.T) {
			err := codexLogin(context.Background(), accountReplay{response: item.response})
			if item.allowed {
				if err != nil {
					t.Fatal(err)
				}
			} else {
				var failure *protocol.Error
				if !errors.As(err, &failure) || failure.Name != "RUNTIME_NOT_LOGGED_IN" {
					t.Fatalf("expected login requirement, got %v", err)
				}
			}
		})
	}
}

func TestCodexAuthenticationDoesNotHideRPCFailure(t *testing.T) {
	failure := errors.New("account service unavailable")
	if err := codexLogin(context.Background(), accountReplay{err: failure}); !errors.Is(err, failure) {
		t.Fatal("account failure was treated as successful authentication", err)
	}
}
