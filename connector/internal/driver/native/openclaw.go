package native

import (
	"context"
	"encoding/json"
	"errors"
	"strings"

	"github.com/SPX-Riddle/duofolk/connector/internal/config"
	"github.com/SPX-Riddle/duofolk/connector/internal/driver"
	"github.com/SPX-Riddle/duofolk/connector/internal/process"
	"github.com/SPX-Riddle/duofolk/connector/internal/protocol"
	"github.com/SPX-Riddle/duofolk/connector/internal/store"
)

// OpenClaw restores a conversation by its Gateway session key, which the mapping remembers.
func openclawBeforeSession(ctx context.Context, o Options, mapping store.Mapping, exists bool, mode string) (acpSessionPrep, error) {
	key := mapping.RuntimeKey
	if key == "" {
		if exists {
			key = "acp-bridge:" + mapping.ID
		} else {
			key = "acp-bridge:duofolk-" + config.UUID()
		}
	}
	model, err := openclawPolicy(ctx, o, key, mode, !exists)
	if err != nil && mode == "full" {
		return acpSessionPrep{
			RuntimeKey: key,
			Model:      model,
			Warning:    "OpenClaw Gateway policy could not be applied; continued with runtime defaults",
		}, nil
	}
	return acpSessionPrep{RuntimeKey: key, Model: model}, err
}

// The ACP mode list is thought level, not a permission boundary. Set the isolated Gateway session policy explicitly.
func openclawPolicy(ctx context.Context, o Options, key, mode string, create bool) (string, error) {
	policy := "full"
	if mode == "restricted" {
		policy = "read-only"
	}
	values := map[string]string{"key": key, "permissionMode": policy}
	method := "sessions.patch"
	if create {
		method = "sessions.create"
		values["cwd"] = o.Agent.Workdir
	}
	params, err := json.Marshal(values)
	if err != nil {
		return "", err
	}
	command, err := process.Command(ctx, o.Agent.Executable, "gateway", "call", method, "--params", string(params), "--json")
	if err != nil {
		return "", err
	}
	command.Env = o.Environment
	command.Dir = o.Agent.Workdir
	out, err := command.Output()
	if err != nil {
		return "", errors.Join(
			protocol.Fail("UNSUPPORTED_RUNTIME", "OpenClaw Gateway cannot apply the required per-session permission policy"),
			driver.ErrOpenClawGateway,
		)
	}
	return parseOpenClawModel(out), nil
}

func parseOpenClawModel(raw []byte) string {
	type openclawModel struct {
		ModelProvider string `json:"modelProvider"`
		Model         string `json:"model"`
	}
	var reply struct {
		Resolved openclawModel `json:"resolved"`
		Entry    openclawModel `json:"entry"`
	}
	// The gateway CLI may emit warnings before the JSON body; scan from the first object brace.
	if i := strings.IndexByte(string(raw), '{'); i >= 0 {
		raw = raw[i:]
	}
	if json.Unmarshal(raw, &reply) != nil {
		return ""
	}
	chosen := reply.Resolved
	if chosen.Model == "" {
		chosen = reply.Entry
	}
	if chosen.Model == "" {
		return ""
	}
	if chosen.ModelProvider != "" && !strings.Contains(chosen.Model, "/") {
		return chosen.ModelProvider + "/" + chosen.Model
	}
	return chosen.Model
}

func openclawAdvice(err error) error { return errors.Join(err, driver.ErrOpenClawGateway) }

func openclawDoctor(ctx context.Context, a config.Agent) []Check {
	cmd, err := process.Command(ctx, a.Executable, "gateway", "call", "health", "--json")
	if err == nil {
		_, err = cmd.Output()
	}
	return []Check{{a.ID + " OpenClaw Gateway", err == nil, "Start the OpenClaw Gateway and check its local authentication."}}
}
