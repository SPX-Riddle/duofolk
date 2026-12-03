package cli

import (
	"bufio"
	"context"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"time"

	"github.com/SPX-Riddle/duofolk/connector/internal/channel"
	"github.com/SPX-Riddle/duofolk/connector/internal/config"
	"github.com/SPX-Riddle/duofolk/connector/internal/control"
	"github.com/SPX-Riddle/duofolk/connector/internal/driver/native"
	"github.com/SPX-Riddle/duofolk/connector/internal/service"
	"github.com/spf13/cobra"
)

type check struct {
	Name   string `json:"name"`
	Passed bool   `json:"passed"`
	Remedy string `json:"remedy,omitempty"`
}

func doctorCommand() *cobra.Command {
	return &cobra.Command{
		Use:   "doctor",
		Short: "diagnose local connector connectivity",
		Args:  cobra.NoArgs,
		RunE: func(cmd *cobra.Command, args []string) error {
			home, err := config.Home()
			if err != nil {
				return err
			}
			checks := []check{}
			ctx, cancel := context.WithTimeout(cmd.Context(), 10*time.Minute)
			defer cancel()
			checks = append(
				checks,
				check{
					"service",
					control.Call(ctx, home, control.Request{Action: "status"}, nil) == nil,
					"duofolk service install; duofolk service start",
				},
			)
			c, err := config.Load(home)
			if err != nil {
				return err
			}
			agents, err := config.Agents(home)
			if err != nil {
				return err
			}
			// Each agent runs its own runtime process, so the slow model round trips overlap.
			results := make([][]check, len(agents))
			var wg sync.WaitGroup
			for i, a := range agents {
				wg.Go(func() { results[i] = agentChecks(ctx, home, c, a) })
			}
			wg.Wait()
			for _, r := range results {
				checks = append(checks, r...)
			}
			checks = append(checks, hostChecks(ctx, home)...)
			printResult(checks)
			return nil
		},
	}
}
func agentChecks(ctx context.Context, home string, c config.Config, a config.Agent) []check {
	checks := []check{}
	token, e := config.Credential(home, a.ID)
	if e == nil {
		_, e = (channel.API{BaseURL: c.BaseURL, Token: token}).Ticket(ctx)
	}
	checks = append(
		checks,
		check{
			a.ID + " credential and instance",
			e == nil,
			"Check the instance URL and network; reconnect the agent if its credential was deactivated.",
		},
	)
	if path, known := service.SavedPATH(home); known {
		_, e = a.Resolve(path)
		checks = append(
			checks,
			check{
				a.ID + " runtime CLI visible to the service",
				e == nil,
				"Run the connect command again from the Agent itself so the directory of its CLI is recorded.",
			},
		)
	}
	_, e = native.ProbeVersion(ctx, a.Runtime, a.Executable)
	checks = append(checks, check{a.ID + " runtime version", e == nil, "Install or upgrade the selected runtime."})
	for _, c := range native.Doctor(ctx, a) {
		checks = append(checks, check{c.Name, c.Passed, c.Remedy})
	}
	checks = append(checks, runtimeChecks(ctx, home, c, a, token)...)
	_, e = os.Stat(filepath.Join(a.SkillDir, "SKILL.md"))
	checks = append(checks, check{a.ID + " platform skill", e == nil, "Run duofolk update to reinstall the platform skill."})
	return checks
}
func logsCommand() *cobra.Command {
	var follow bool
	cmd := &cobra.Command{
		Use:   "logs [agent]",
		Short: "show local diagnostic logs",
		Args:  cobra.MaximumNArgs(1),
		RunE: func(cmd *cobra.Command, args []string) error {
			home, err := config.Home()
			if err != nil {
				return err
			}
			dir, prefix := filepath.Join(home, "logs"), "duofolk-"
			if len(args) > 0 {
				a, err := findAgent(home, args[0])
				if err != nil {
					return err
				}
				dir = filepath.Join(dir, "agents")
				prefix = a.ID + "-"
			}
			var path string
			var offset int64
			for {
				entries, err := os.ReadDir(dir)
				if err != nil && !os.IsNotExist(err) {
					return err
				}
				names := []string{}
				for _, entry := range entries {
					if !entry.IsDir() && strings.HasPrefix(entry.Name(), prefix) && strings.HasSuffix(entry.Name(), ".log") {
						names = append(names, entry.Name())
					}
				}
				sort.Strings(names)
				if len(names) > 0 {
					next := filepath.Join(dir, names[len(names)-1])
					if path != next {
						path = next
						offset = 0
					}
					f, err := os.Open(path)
					if err != nil {
						return err
					}
					if _, err = f.Seek(offset, io.SeekStart); err != nil {
						f.Close()
						return err
					}
					reader := bufio.NewReader(f)
					for {
						line, err := reader.ReadString('\n')
						if len(line) > 0 {
							offset += int64(len(line))
							fmt.Print(line)
						}
						if err != nil {
							break
						}
					}
					_ = f.Close()
				}
				if !follow {
					return nil
				}
				select {
				case <-cmd.Context().Done():
					return nil
				case <-time.After(time.Second):
				}
			}
		},
	}
	cmd.Flags().BoolVarP(&follow, "follow", "f", false, "follow new log output")
	return cmd
}
