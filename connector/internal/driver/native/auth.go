package native

import (
	"context"
	"encoding/json"

	"github.com/SPX-Riddle/duofolk/connector/internal/process"
	"github.com/SPX-Riddle/duofolk/connector/internal/protocol"
)

// The login checks start processes; tests replace them to count the calls.
var (
	claudeLoginCheck = claudeLogin
	piLoginCheck     = piLogin
)

func codexLogin(ctx context.Context, client codexRPC) error {
	var account struct {
		Account            json.RawMessage `json:"account"`
		RequiresOpenAIAuth *bool           `json:"requiresOpenaiAuth"`
	}
	if err := client.Call(ctx, "account/read", map[string]bool{"refreshToken": false}, &account); err != nil {
		return err
	}
	// Custom providers can authenticate independently of an OpenAI account.
	requiresLogin := account.RequiresOpenAIAuth == nil || *account.RequiresOpenAIAuth
	if requiresLogin && (len(account.Account) == 0 || string(account.Account) == "null") {
		return protocol.Fail("RUNTIME_NOT_LOGGED_IN", "run codex login first")
	}
	return nil
}

func claudeLogin(ctx context.Context, o Options) error {
	cmd, err := process.Command(ctx, o.Agent.Executable, "auth", "status", "--json")
	if err != nil {
		return err
	}
	cmd.Env = o.Environment
	cmd.Dir = o.Agent.Workdir
	b, err := cmd.Output()
	if err != nil {
		return protocol.Fail("RUNTIME_NOT_LOGGED_IN", "run claude auth login first")
	}
	var response struct {
		LoggedIn bool `json:"loggedIn"`
	}
	if json.Unmarshal(b, &response) != nil || !response.LoggedIn {
		return protocol.Fail("RUNTIME_NOT_LOGGED_IN", "run claude auth login first")
	}
	return nil
}
func piLogin(ctx context.Context, o Options) (string, error) {
	p, err := process.Start(ctx, o.Agent.Executable, []string{"--mode", "rpc", "--no-session"}, o.Environment, o.Agent.Workdir, o.Stderr)
	if err != nil {
		return "", err
	}
	defer func() { _ = p.Close() }()
	if err = p.Write([]byte(`{"type":"get_state","id":"duofolk-auth"}`)); err != nil {
		return "", err
	}
	for {
		select {
		case <-ctx.Done():
			return "", ctx.Err()
		case raw, ok := <-p.Lines:
			if !ok {
				return "", protocol.Fail("RUNTIME_CRASHED", "pi exited during authentication check")
			}
			var state struct {
				Type, ID, Command string
				Success           bool
				Data              struct{ Model struct{ ID, Provider string } }
			}
			// Only the answer to this request counts, as in waitReady.
			if json.Unmarshal(raw, &state) != nil || state.Command != "get_state" || state.ID != "duofolk-auth" {
				continue
			}
			model := state.Data.Model
			if !state.Success || model.ID == "" || model.Provider == "" {
				return "", protocol.Fail("RUNTIME_NOT_LOGGED_IN", "configure a pi model and provider first")
			}
			cmd, err := process.Command(
				ctx,
				o.Agent.Executable,
				"auth",
				"check",
				"--provider",
				model.Provider,
				"--model",
				model.ID,
				"--json",
			)
			if err != nil {
				return "", err
			}
			cmd.Env = o.Environment
			cmd.Dir = o.Agent.Workdir
			b, err := cmd.Output()
			var auth struct{ Status string }
			if err != nil || json.Unmarshal(b, &auth) != nil || auth.Status != "ready" {
				return "", protocol.Fail("RUNTIME_NOT_LOGGED_IN", "authenticate the selected pi provider first")
			}
			return model.ID, nil
		}
	}
}
