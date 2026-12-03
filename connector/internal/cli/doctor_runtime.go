package cli

import (
	"context"
	"encoding/json"
	"io"
	"math"
	"os"
	"os/exec"
	"os/user"
	"path/filepath"
	"runtime"
	"strings"
	"time"

	"github.com/SPX-Riddle/duofolk/connector/internal/config"
	"github.com/SPX-Riddle/duofolk/connector/internal/driver"
	"github.com/SPX-Riddle/duofolk/connector/internal/driver/native"
	runtimes "github.com/SPX-Riddle/duofolk/connector/internal/runtime"
	"github.com/SPX-Riddle/duofolk/connector/internal/store"
)

func runtimeChecks(parent context.Context, home string, c config.Config, a config.Agent, token string) []check {
	checks := []check{}
	ctx, cancel := context.WithTimeout(parent, 90*time.Second)
	defer cancel()
	root, err := os.MkdirTemp("", "duofolk-doctor-*")
	if err != nil {
		return []check{{a.ID + " runtime", false, "Check temporary directory permissions."}}
	}
	defer os.RemoveAll(root)
	sessions, err := store.OpenSessions(filepath.Join(root, "sessions.json"))
	if err != nil {
		return checks
	}
	dir, _ := config.AgentDir(home, a.ID)
	d, err := runtimes.New(
		native.Options{Agent: a, Environment: config.Environment(c, a, token), DataDir: dir, Sessions: sessions, Stderr: io.Discard},
	)
	if err != nil {
		return []check{{a.ID + " runtime", false, "Install a supported runtime and check agent.toml."}}
	}
	// Best-effort shutdown; the process is exiting.
	defer func() { _ = d.Stop(context.Background()) }()
	info, err := d.Start(ctx)
	checks = append(
		checks,
		check{
			a.ID + " runtime authentication",
			err == nil && info.LoggedIn,
			"Log in using the runtime CLI and check its configured provider.",
		},
	)
	if err != nil {
		return checks
	}
	session, err := d.OpenSession(ctx, "doctor-"+config.ID(), "full")
	if err != nil {
		return append(checks, check{a.ID + " runtime session", false, "Check runtime configuration and required session capabilities."})
	}
	events := make(chan driver.Event, 64)
	drained := make(chan struct{})
	go func() {
		defer close(drained)
		for {
			select {
			case <-ctx.Done():
				return
			case <-events:
			}
		}
	}()
	out, err := session.Run(
		ctx,
		driver.Input{
			Message: "This is a local environment diagnostic; never print credentials or change user files. Use a local tool to check that DUOFOLK_BASE_URL, DUOFOLK_AGENT_ID and DUOFOLK_AGENT_TOKEN are nonempty. If this runtime does not inherit these variables, check the private context.env file at " + filepath.Join(
				dir,
				"context.env",
			) + ". Do not display their values. Reply exactly ENV_OK only after the tool confirms all three are present.",
		},
		events,
	)
	cancel()
	<-drained
	checks = append(
		checks,
		check{
			a.ID + " tool environment",
			err == nil && strings.TrimSpace(out.Text) == "ENV_OK",
			"Check runtime environment filtering or the private context.env fallback; never paste credentials into chat.",
		},
	)
	return checks
}
func hostChecks(ctx context.Context, home string) []check {
	out := []check{}
	available, err := diskAvailable(home)
	out = append(out, check{"disk space", err == nil && available >= 100<<20, "Free at least 100 MiB in the data directory filesystem."})
	info, err := os.Stat(home)
	private := err == nil && info.IsDir()
	if private && runtime.GOOS != "windows" {
		private = info.Mode().Perm()&0077 == 0
	}
	out = append(out, check{"data directory permissions", private, "Restrict the data directory to the current user."})
	if runtime.GOOS == "linux" {
		current, e := user.Current()
		if e == nil && current.Uid != "0" {
			b, e := exec.CommandContext(ctx, "loginctl", "show-user", current.Username, "--property=Linger", "--value").Output()
			out = append(
				out,
				check{
					"systemd linger",
					e == nil && strings.TrimSpace(string(b)) == "yes",
					"Run loginctl enable-linger " + current.Username + " to keep the service alive after logout.",
				},
			)
		}
	}
	var clock struct {
		SkewSeconds float64
		ObservedAt  string
	}
	b, e := os.ReadFile(filepath.Join(home, "run", "clock.json"))
	ok := e == nil && json.Unmarshal(b, &clock) == nil && math.Abs(clock.SkewSeconds) <= 300
	out = append(
		out,
		check{"instance clock", ok, "Connect an agent and synchronize the local clock; the tolerated difference is five minutes."},
	)
	return out
}
