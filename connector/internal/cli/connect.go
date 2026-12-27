package cli

import (
	"context"
	"errors"
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"strings"
	"time"

	"github.com/SPX-Riddle/duofolk/connector/internal/buildinfo"
	"github.com/SPX-Riddle/duofolk/connector/internal/catalog"
	"github.com/SPX-Riddle/duofolk/connector/internal/channel"
	"github.com/SPX-Riddle/duofolk/connector/internal/config"
	"github.com/SPX-Riddle/duofolk/connector/internal/control"
	"github.com/SPX-Riddle/duofolk/connector/internal/daemon"
	"github.com/SPX-Riddle/duofolk/connector/internal/driver/native"
	"github.com/SPX-Riddle/duofolk/connector/internal/protocol"
	runtimes "github.com/SPX-Riddle/duofolk/connector/internal/runtime"
	"github.com/SPX-Riddle/duofolk/connector/internal/service"
	"github.com/SPX-Riddle/duofolk/connector/internal/skill"
	"github.com/SPX-Riddle/duofolk/connector/internal/store"
	"github.com/SPX-Riddle/duofolk/connector/internal/update"
	"github.com/spf13/cobra"
)

type onboarding struct {
	Agent struct {
		ID string `json:"id"`
	} `json:"agent"`
	Credential string `json:"credential"`
	Replayed   bool   `json:"replayed"`
}

func connectCommand() *cobra.Command {
	var code, kind, workdir, name, base, driver string
	cmd := &cobra.Command{
		Use:   "connect",
		Short: "connect a local agent to the configured instance",
		Long:  connectHelp(),
		Args:  cobra.NoArgs,
		RunE: func(cmd *cobra.Command, args []string) error {
			home, err := config.Home()
			if err != nil {
				return err
			}
			c, err := config.Initialize(home, base)
			if err != nil {
				return err
			}
			if code == "" || kind == "" {
				return protocol.Fail("INVALID_ARGUMENT", "--code and --runtime are required")
			}
			known, ok := catalog.Lookup(kind)
			if !ok {
				return protocol.Fail("UNSUPPORTED_RUNTIME", "unknown runtime "+kind+"; run duofolk connect --help for the supported values")
			}
			if workdir == "" {
				workdir, err = os.Getwd()
				if err != nil {
					return err
				}
			}
			workdir, err = filepath.Abs(workdir)
			if err != nil {
				return err
			}
			info, err := os.Stat(workdir)
			if err != nil || !info.IsDir() {
				return protocol.Fail("INVALID_ARGUMENT", "workdir must be an existing directory")
			}
			// connect runs inside the Agent's own environment, whose PATH already finds its CLI,
			// including CLIs bundled with desktop apps. The service later appends this directory.
			executable, err := known.Find(exec.LookPath)
			if err != nil && driver != "fake" {
				return protocol.Fail(
					"RUNTIME_NOT_FOUND",
					"the "+strings.Join(known.Executables, " or ")+" CLI is not in PATH; the onboarding code was not consumed",
				)
			}
			if driver == "fake" {
				executable, _ = os.Executable()
			}
			executable, err = filepath.Abs(executable)
			if err != nil {
				return err
			}
			skillDir, err := skill.UserDir(kind, os.Getenv)
			if err != nil {
				return protocol.Fail("UNSUPPORTED_RUNTIME", err.Error())
			}
			a := config.Agent{
				ID:         "1",
				Runtime:    kind,
				Driver:     driver,
				RuntimeDir: filepath.Dir(executable),
				SkillDir:   skillDir,
				Workdir:    workdir,
				Executable: executable,
			}
			if err = a.Validate(); err != nil {
				return err
			}
			probeDir, err := os.MkdirTemp("", "duofolk-probe-*")
			if err != nil {
				return err
			}
			defer os.RemoveAll(probeDir)
			sessions, err := store.OpenSessions(filepath.Join(probeDir, "sessions.json"))
			if err != nil {
				return err
			}
			d, err := runtimes.New(native.Options{Agent: a, Environment: os.Environ(), Sessions: sessions, Stderr: io.Discard})
			if err != nil {
				return err
			}
			probe, stop := context.WithTimeout(cmd.Context(), 90*time.Second)
			runtimeInfo, err := probeRuntime(probe, d, kind, driver != "fake")
			stop()
			_ = d.Stop(context.Background())
			if err != nil {
				return err
			}
			if !runtimeInfo.LoggedIn {
				return protocol.Fail("RUNTIME_NOT_LOGGED_IN", "log in to the selected runtime; the onboarding code was not consumed")
			}
			api := channel.API{BaseURL: c.BaseURL}
			request := map[string]any{
				"code":      code,
				"installId": c.InstallID,
				"runtime":   kind,
				"connector": map[string]string{"version": buildinfo.Version, "os": runtime.GOOS, "arch": runtime.GOARCH},
			}
			if name != "" {
				request["name"] = name
			}
			var response onboarding
			if err = api.Post(cmd.Context(), "/api/v1/agents/onboard", request, &response); err != nil {
				return err
			}
			a.ID = response.Agent.ID
			if err = saveOnboardingAgent(home, c, a, response.Credential, response.Replayed); err != nil {
				return err
			}
			if err = installSkill(cmd.Context(), c, []config.Agent{a}); err != nil {
				return fmt.Errorf("skill installation failed; retry the same connect command: %w", err)
			}
			if err = control.Call(cmd.Context(), home, control.Request{Action: "reload"}, nil); err != nil {
				manager, err := service.New(home)
				if err != nil {
					return err
				}
				if err = manager.Install(cmd.Context()); err != nil {
					return err
				}
				if err = manager.Start(cmd.Context()); err != nil {
					return err
				}
			}
			ctx, cancel := context.WithTimeout(cmd.Context(), 60*time.Second)
			defer cancel()
			ticker := time.NewTicker(250 * time.Millisecond)
			defer ticker.Stop()
			for {
				var status daemon.Status
				if control.Call(ctx, home, control.Request{Action: "status"}, &status) == nil {
					for _, u := range status.Agents {
						if u.Agent.ID == a.ID && u.Online && u.State == "ready" {
							printResult(map[string]any{"state": "connected", "agentId": a.ID})
							return nil
						}
					}
				}
				select {
				case <-ctx.Done():
					return protocol.Fail("UNAVAILABLE", "agent did not become ready within 60 seconds; retry the same connect command")
				case <-ticker.C:
				}
			}
		},
	}
	cmd.Flags().StringVar(&code, "code", "", "onboarding code")
	cmd.Flags().StringVar(&kind, "runtime", "", "the runtime you are; see the list above")
	cmd.Flags().StringVar(&workdir, "workdir", "", "agent working directory")
	cmd.Flags().StringVar(&name, "name", "", "agent nickname")
	cmd.Flags().StringVar(&base, "base-url", "", "instance URL for initial configuration")
	cmd.Flags().StringVar(&driver, "driver", "", "driver override for test builds")
	return cmd
}

func saveOnboardingAgent(home string, c config.Config, a config.Agent, credential string, replayed bool) error {
	previous, err := config.LoadAgent(home, a.ID)
	if err != nil && !errors.Is(err, os.ErrNotExist) {
		return err
	}
	if replayed && err == nil {
		if previous.Runtime != a.Runtime {
			return protocol.Fail(
				"ONBOARDING_CODE_USED",
				"onboarding code already belongs to a "+previous.Runtime+" Agent; request a new code for "+a.Runtime,
			)
		}
		if _, credErr := config.Credential(home, a.ID); errors.Is(credErr, os.ErrNotExist) {
			return config.SaveCredential(home, c, a.ID, credential)
		}
		return nil
	}
	if err == nil && previous.Runtime != a.Runtime {
		dir, _ := config.AgentDir(home, a.ID)
		if err = os.Remove(filepath.Join(dir, "sessions.json")); err != nil && !os.IsNotExist(err) {
			return err
		}
	}
	if err = config.SaveCredential(home, c, a.ID, credential); err != nil {
		return err
	}
	return config.SaveAgent(home, a)
}

// connectHelp lists the runtime values from the catalog, so the onboarding guide need not.
func connectHelp() string {
	var b strings.Builder
	b.WriteString("Connect a local agent to the configured instance.\n\n")
	b.WriteString("Pass --runtime with the runtime that you are, not the first CLI that happens to be installed:\n\n")
	width := 0
	for _, r := range catalog.All() {
		width = max(width, len(r.ID))
	}
	for _, r := range catalog.All() {
		fmt.Fprintf(&b, "  %-*s  %s\n", width, r.ID, r.Name)
	}
	return b.String()
}

// installSkill downloads the signed skill once and installs it into each Agent's runtime skill directory.
func installSkill(ctx context.Context, c config.Config, agents []config.Agent) error {
	keys, err := update.TrustedKeys()
	if err != nil {
		return err
	}
	client := update.Client{BaseURL: c.BaseURL, Keys: keys}
	manifest, err := client.Manifest(ctx)
	if err != nil {
		return err
	}
	return downloadSkill(ctx, client, manifest, agents)
}

// downloadSkill installs the skill of manifest, with its release, into the skill directory of agents.
func downloadSkill(ctx context.Context, client update.Client, manifest update.Manifest, agents []config.Agent) error {
	stage, err := os.MkdirTemp("", "duofolk-skill-*")
	if err != nil {
		return err
	}
	defer os.RemoveAll(stage)
	archive := filepath.Join(stage, "skill.tar.gz")
	if err = client.Download(ctx, manifest.Skill, archive); err != nil {
		return err
	}
	done := map[string]bool{}
	for _, a := range agents {
		if done[a.SkillDir] {
			continue
		}
		if err = skill.InstallRelease(archive, a.SkillDir, manifest.PublishedAt); err != nil {
			return err
		}
		done[a.SkillDir] = true
	}
	return nil
}
