package cli

import (
	"context"
	"encoding/json"
	"os"
	"path/filepath"
	"time"

	"github.com/SPX-Riddle/duofolk/connector/internal/protocol"

	"github.com/SPX-Riddle/duofolk/connector/internal/buildinfo"
	"github.com/SPX-Riddle/duofolk/connector/internal/config"
	"github.com/SPX-Riddle/duofolk/connector/internal/control"
	"github.com/SPX-Riddle/duofolk/connector/internal/daemon"
	"github.com/spf13/cobra"
)

func statusCommand() *cobra.Command {
	return &cobra.Command{
		Use:   "status",
		Short: "show local connector status",
		Args:  cobra.NoArgs,
		RunE: func(cmd *cobra.Command, args []string) error {
			home, err := config.Home()
			if err != nil {
				return err
			}
			ctx, cancel := context.WithTimeout(cmd.Context(), 3*time.Second)
			defer cancel()
			var status daemon.Status
			if err = control.Call(ctx, home, control.Request{Action: "status"}, &status); err != nil {
				reason, _ := os.ReadFile(filepath.Join(home, "run", "stopped-reason"))
				printResult(
					map[string]any{
						"state":       "stopped",
						"version":     buildinfo.Version,
						"development": buildinfo.Development == "true",
						"detail":      string(reason),
					},
				)
				return nil
			}
			if !jsonOutput {
				for i := range status.Agents {
					value, _ := status.Agents[i].Turns["lastActivity"].(string)
					if stamp, e := time.Parse(protocol.TimeFormat, value); e == nil {
						status.Agents[i].Turns["lastActivity"] = stamp.Local().Format(protocol.TimeFormat + " MST")
					}
				}
			}
			var last any
			if b, e := os.ReadFile(filepath.Join(home, "update", "last.json")); e == nil {
				_ = json.Unmarshal(b, &last)
			}
			printResult(struct {
				daemon.Status
				LastUpdate any `json:"lastUpdate,omitempty"`
			}{status, last})
			return nil
		},
	}
}
