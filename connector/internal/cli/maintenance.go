package cli

import (
	"context"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"runtime"
	"time"

	"github.com/SPX-Riddle/duofolk/connector/internal/buildinfo"
	"github.com/SPX-Riddle/duofolk/connector/internal/config"
	"github.com/SPX-Riddle/duofolk/connector/internal/control"
	"github.com/SPX-Riddle/duofolk/connector/internal/daemon"
	"github.com/SPX-Riddle/duofolk/connector/internal/driver/native"
	"github.com/SPX-Riddle/duofolk/connector/internal/service"
	"github.com/SPX-Riddle/duofolk/connector/internal/store"
	"github.com/SPX-Riddle/duofolk/connector/internal/update"
	"github.com/spf13/cobra"
)

func updateCommand() *cobra.Command {
	var check, allow bool
	var version string
	cmd := &cobra.Command{
		Use:   "update",
		Short: "check or schedule a signed update",
		Args:  cobra.NoArgs,
		RunE: func(cmd *cobra.Command, args []string) error {
			home, err := config.Home()
			if err != nil {
				return err
			}
			c, err := config.Load(home)
			if err != nil {
				return err
			}
			keys, err := update.TrustedKeys()
			if err != nil {
				return err
			}
			client := update.Client{BaseURL: c.BaseURL, Keys: keys}
			manifest, rawManifest, signature, err := client.SignedManifest(cmd.Context())
			if err != nil {
				return err
			}
			if version != "" && version != manifest.Version {
				return fmt.Errorf("requested version is not present in the instance's signed manifest")
			}
			comparison := native.Compare(manifest.Version, buildinfo.Version)
			if comparison < 0 && !allow {
				return fmt.Errorf("downgrade requires --allow-downgrade --version")
			}
			if allow && version == "" {
				return fmt.Errorf("--allow-downgrade requires an explicit --version")
			}
			if check || comparison == 0 {
				result := map[string]any{
					"currentVersion":   buildinfo.Version,
					"availableVersion": manifest.Version,
					"updateAvailable":  comparison > 0,
				}
				if !check {
					// Same release: restore the release's skill in case it was edited or removed locally.
					agents, err := config.Agents(home)
					if err != nil {
						return err
					}
					if err = downloadSkill(cmd.Context(), client, manifest.Skill, agents); err != nil {
						return err
					}
					result["skillReinstalled"] = true
				}
				printResult(result)
				return nil
			}
			artifact, ok := manifest.Connector[runtime.GOOS+"-"+runtime.GOARCH]
			if !ok {
				return fmt.Errorf("no signed artifact for this platform")
			}
			candidate := filepath.Join(home, "update", "candidate")
			if runtime.GOOS == "windows" {
				candidate += ".exe"
			}
			if err = client.Download(cmd.Context(), artifact, candidate); err != nil {
				return err
			}
			agents, err := config.Agents(home)
			if err != nil {
				return err
			}
			if err = downloadSkill(cmd.Context(), client, manifest.Skill, agents); err != nil {
				return err
			}
			exe, err := os.Executable()
			if err != nil {
				return err
			}
			p := update.Plan{
				Manifest:     rawManifest,
				Signature:    signature,
				Version:      manifest.Version,
				Candidate:    candidate,
				Executable:   exe,
				Artifact:     artifact,
				OnlineAgents: []string{},
			}
			var status daemon.Status
			if control.Call(cmd.Context(), home, control.Request{Action: "status"}, &status) == nil {
				for _, a := range status.Agents {
					if a.Online {
						p.OnlineAgents = append(p.OnlineAgents, a.Agent.ID)
					}
				}
			}
			data, err := json.Marshal(p)
			if err != nil {
				return err
			}
			planPath := filepath.Join(home, "update", "plan.json")
			if err = store.AtomicWrite(planPath, data, 0600); err != nil {
				return err
			}
			action := control.Request{Action: "update"}
			if scheduled, err := schedule(cmd.Context(), home, action); scheduled || err != nil {
				return err
			}
			payload, _ := json.Marshal(action)
			var response any
			if control.Call(cmd.Context(), home, control.Request{Action: "schedule", Payload: payload}, &response) == nil {
				printResult(response)
				return nil
			}
			if err = perform(cmd.Context(), home, action); err != nil {
				return err
			}
			printResult("update scheduled")
			return nil
		},
	}
	cmd.Flags().BoolVar(&check, "check", false, "only verify and compare the signed manifest")
	cmd.Flags().BoolVar(&allow, "allow-downgrade", false, "allow an explicitly selected older signed release")
	cmd.Flags().StringVar(&version, "version", "", "require a specific signed release version")
	return cmd
}
func uninstallCommand() *cobra.Command {
	return &cobra.Command{
		Use:   "uninstall",
		Short: "deactivate local agents and remove connector data",
		Args:  cobra.NoArgs,
		RunE: func(cmd *cobra.Command, args []string) error {
			home, err := config.Home()
			if err != nil {
				return err
			}
			r := control.Request{Action: "uninstall"}
			if scheduled, err := schedule(cmd.Context(), home, r); scheduled || err != nil {
				return err
			}
			if err = perform(cmd.Context(), home, r); err != nil {
				return err
			}
			printResult("uninstall scheduled")
			return nil
		},
	}
}
func perform(ctx context.Context, home string, r control.Request) error {
	manager, err := service.New(home)
	if err != nil {
		return err
	}
	switch r.Action {
	case "agent-remove":
		a, err := config.LoadAgent(home, r.AgentID)
		if err != nil {
			return err
		}
		return removeAgent(ctx, home, a)
	case "update", "uninstall", "service-stop", "service-restart":
		return startJob(ctx, manager, home, r.Action)
	default:
		return fmt.Errorf("unknown maintenance action")
	}
}

// startJob runs action in a one-shot job outside the service, from a copy of this executable.
func startJob(ctx context.Context, manager service.Manager, home, action string) error {
	running, err := sweepJobs(ctx, manager, home, time.Now())
	if err != nil {
		return err
	}
	if running {
		// A repeated update request while one is being installed has nothing left to do.
		if action == "update" {
			return nil
		}
		return errJobRunning
	}
	// Copy the helper before replacing/removing the running installation.
	jobID := config.ID()
	helperDir := filepath.Join(home, "update", jobID)
	if action == "uninstall" {
		helperDir, err = os.MkdirTemp("", "duofolk-uninstall-*")
		if err != nil {
			return err
		}
	}
	// The OS shows this file name in background-activity notices.
	helper := filepath.Join(helperDir, helperName())
	binary, err := os.ReadFile(manager.Executable)
	if err != nil {
		_ = os.RemoveAll(helperDir)
		return err
	}
	if err = store.AtomicWrite(helper, binary, 0700); err != nil {
		_ = os.RemoveAll(helperDir)
		return err
	}
	manager.Executable = helper
	if err = manager.OneShot(ctx, jobID, []string{"maintenance", action, "--home", home, "--job-id", jobID}); err != nil {
		// The job never ran, so nothing else removes its registration and helper copy.
		_ = manager.CleanupJob(context.Background(), jobID)
		_ = os.RemoveAll(helperDir)
		return err
	}
	return nil
}
func maintenanceCommand() *cobra.Command {
	var jobID string
	command := &cobra.Command{
		Use:    "maintenance <action>",
		Hidden: true,
		Args:   cobra.ExactArgs(1),
		RunE: func(cmd *cobra.Command, args []string) error {
			home, err := config.Home()
			if err != nil {
				return err
			}
			manager, err := service.New(home)
			if err != nil {
				return err
			}
			if jobID != "" {
				// Best-effort cleanup; a leftover job is removed by the next maintenance run.
				defer func() { _ = manager.CleanupJob(context.Background(), jobID) }()
				defer removeOwnJobDir(manager.Executable, jobID)
			}
			switch args[0] {
			case "update":
				b, err := os.ReadFile(filepath.Join(home, "update", "plan.json"))
				if err != nil {
					return err
				}
				var p update.Plan
				if err = json.Unmarshal(b, &p); err != nil {
					return err
				}
				keys, err := update.TrustedKeys()
				if err != nil {
					return err
				}
				if err = p.Verify(keys); err != nil {
					return err
				}
				return update.Apply(
					cmd.Context(),
					p,
					update.ApplyOptions{Home: home, Service: manager, Healthy: func(ctx context.Context, p update.Plan) bool {
						probe, cancel := context.WithTimeout(ctx, 2*time.Second)
						defer cancel()
						var status daemon.Status
						if control.Call(probe, home, control.Request{Action: "status"}, &status) != nil || status.Version != p.Version {
							return false
						}
						online := map[string]bool{}
						for _, a := range status.Agents {
							online[a.Agent.ID] = a.Online
						}
						for _, id := range p.OnlineAgents {
							if !online[id] {
								return false
							}
						}
						return true
					}},
				)
			case "uninstall":
				agents, err := config.Agents(home)
				if err != nil {
					return err
				}
				for _, a := range agents {
					if err = removeAgent(cmd.Context(), home, a); err != nil {
						return err
					}
				}
				if err = manager.Uninstall(cmd.Context()); err != nil {
					return err
				}
				return os.RemoveAll(home)
			case "service-stop":
				return manager.Stop(cmd.Context())
			case "service-restart":
				return manager.Restart(cmd.Context())
			default:
				return fmt.Errorf("unsupported maintenance action")
			}
		},
	}
	command.Flags().StringVar(&jobID, "job-id", "", "supervisor job identifier")
	return command
}
