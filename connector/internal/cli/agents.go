// Package cli is the command line of the connector.
package cli

import (
	"context"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"time"

	"github.com/SPX-Riddle/duofolk/connector/internal/protocol"

	"github.com/SPX-Riddle/duofolk/connector/internal/channel"
	"github.com/SPX-Riddle/duofolk/connector/internal/config"
	"github.com/SPX-Riddle/duofolk/connector/internal/control"
	"github.com/SPX-Riddle/duofolk/connector/internal/skill"
	"github.com/SPX-Riddle/duofolk/connector/internal/store"
	"github.com/spf13/cobra"
)

func findAgent(home, value string) (config.Agent, error) {
	agents, err := config.Agents(home)
	if err != nil {
		return config.Agent{}, err
	}
	for _, a := range agents {
		if a.ID == value {
			return a, nil
		}
	}
	return config.Agent{}, fmt.Errorf("no local agent has ID %q", value)
}
func agentCommand() *cobra.Command {
	group := &cobra.Command{Use: "agent", Short: "manage local agents"}
	group.AddCommand(&cobra.Command{Use: "list", Args: cobra.NoArgs, RunE: func(cmd *cobra.Command, args []string) error {
		home, err := config.Home()
		if err != nil {
			return err
		}
		agents, err := config.Agents(home)
		if err != nil {
			return err
		}
		printResult(agents)
		return nil
	}})
	var workdir string
	edit := &cobra.Command{Use: "config <agent>", Args: cobra.ExactArgs(1), RunE: func(cmd *cobra.Command, args []string) error {
		home, err := config.Home()
		if err != nil {
			return err
		}
		a, err := findAgent(home, args[0])
		if err != nil {
			return err
		}
		if cmd.Flags().Changed("workdir") {
			a.Workdir, err = filepath.Abs(workdir)
			if err != nil {
				return err
			}
			info, err := os.Stat(a.Workdir)
			if err != nil || !info.IsDir() {
				return fmt.Errorf("workdir must be an existing directory")
			}
		}
		if err = config.SaveAgent(home, a); err != nil {
			return err
		}
		_ = control.Call(cmd.Context(), home, control.Request{Action: "reload"}, nil)
		printResult(a)
		return nil
	}}
	edit.Flags().StringVar(&workdir, "workdir", "", "agent working directory")
	group.AddCommand(edit)
	group.AddCommand(&cobra.Command{Use: "remove <agent>", Args: cobra.ExactArgs(1), RunE: func(cmd *cobra.Command, args []string) error {
		home, err := config.Home()
		if err != nil {
			return err
		}
		a, err := findAgent(home, args[0])
		if err != nil {
			return err
		}
		request := control.Request{Action: "agent-remove", AgentID: a.ID}
		if scheduled, err := schedule(cmd.Context(), home, request); scheduled || err != nil {
			return err
		}
		return removeAgent(cmd.Context(), home, a)
	}})
	return group
}
func schedule(ctx context.Context, home string, action control.Request) (bool, error) {
	agent := os.Getenv("DUOFOLK_AGENT_ID")
	if agent == "" {
		return false, nil
	}
	body, err := json.Marshal(action)
	if err != nil {
		return false, err
	}
	var response any
	err = control.Call(ctx, home, control.Request{Action: "schedule", AgentID: agent, Payload: body}, &response)
	if err == nil {
		printResult(response)
	}
	return err == nil, err
}
func removeAgent(ctx context.Context, home string, a config.Agent) error {
	dir, err := config.AgentDir(home, a.ID)
	if err != nil {
		return err
	}
	c, err := config.Load(home)
	if err != nil {
		return err
	}
	token, err := config.Credential(home, a.ID)
	if err != nil {
		return err
	}
	opPath := filepath.Join(dir, "uninstall-operation.json")
	operation := struct {
		ID        string             `json:"operationId"`
		CreatedAt protocol.Timestamp `json:"requestCreatedAt"`
	}{ID: config.ID(), CreatedAt: protocol.UTC(time.Now())}
	b, err := os.ReadFile(opPath)
	if os.IsNotExist(err) {
		b, err = json.Marshal(operation)
		if err == nil {
			err = store.AtomicWrite(opPath, b, 0600)
		}
	} else if err == nil {
		err = json.Unmarshal(b, &operation)
	}
	if err != nil {
		return err
	}
	api := channel.API{BaseURL: c.BaseURL, Token: token}
	accepted := api.Post(ctx, "/api/v1/agents/self/uninstall", operation, nil) == nil
	_ = control.Call(ctx, home, control.Request{Action: "stop-agent", AgentID: a.ID}, nil)
	if err = os.RemoveAll(dir); err != nil {
		return err
	}
	if err = removeUnusedSkill(home, a.SkillDir); err != nil {
		return err
	}
	notice := "Local data removed; platform deactivation accepted."
	if !accepted {
		notice = "Local data removed; platform deactivation unconfirmed. Deactivate this agent on the web."
	}
	printResult(map[string]any{"agentId": a.ID, "deactivationConfirmed": accepted, "notice": notice})
	return nil
}

// removeUnusedSkill deletes the platform skill from a runtime once no local Agent of that runtime remains.
func removeUnusedSkill(home, dir string) error {
	if filepath.Base(dir) != skill.Name {
		return nil
	}
	remaining, err := config.Agents(home)
	if err != nil {
		return err
	}
	for _, other := range remaining {
		if other.SkillDir == dir {
			return nil
		}
	}
	return os.RemoveAll(dir)
}
