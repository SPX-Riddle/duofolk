//go:build duofolk_fake

// Command web-fixture runs the real connector with test-only Agent drivers.
package main

import (
	"context"
	"encoding/json"
	"fmt"
	"os"
	"os/signal"
	"path/filepath"
	"syscall"

	"github.com/SPX-Riddle/duofolk/connector/internal/config"
	"github.com/SPX-Riddle/duofolk/connector/internal/daemon"
)

type fixture struct {
	BaseURL string
	Agents  []struct{ ID, Credential, Name string }
}

func main() {
	var input fixture
	if err := json.NewDecoder(os.Stdin).Decode(&input); err != nil {
		panic("invalid private fixture")
	}
	home, err := os.MkdirTemp("", "duofolk-web-fixture-")
	if err != nil {
		panic(err)
	}
	defer os.RemoveAll(home)
	c, err := config.Initialize(home, input.BaseURL)
	if err != nil {
		panic(err)
	}
	exe, err := os.Executable()
	if err != nil {
		panic(err)
	}
	for _, a := range input.Agents {
		agent := config.Agent{
			ID:         a.ID,
			Runtime:    "codex",
			Driver:     "fake",
			RuntimeDir: filepath.Dir(exe),
			SkillDir:   filepath.Join(home, "skills", "duofolk"),
			Workdir:    home,
		}
		if err = config.SaveAgent(home, agent); err != nil {
			panic(err)
		}
		if err = config.SaveCredential(home, c, a.ID, a.Credential); err != nil {
			panic(err)
		}
	}
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	fmt.Println("fixture initialized")
	if err = (&daemon.Daemon{Home: home}).Run(ctx); err != nil && ctx.Err() == nil {
		panic(err)
	}
}
