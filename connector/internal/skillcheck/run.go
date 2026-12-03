// Package skillcheck drives opt-in behavioral checks with a real native runtime.
// Fixtures and responses are private; platform assertions belong to the harness.
package skillcheck

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"time"

	"github.com/SPX-Riddle/duofolk/connector/internal/config"
	"github.com/SPX-Riddle/duofolk/connector/internal/driver"
	"github.com/SPX-Riddle/duofolk/connector/internal/driver/native"
	runtimes "github.com/SPX-Riddle/duofolk/connector/internal/runtime"
	"github.com/SPX-Riddle/duofolk/connector/internal/skill"
	"github.com/SPX-Riddle/duofolk/connector/internal/store"
)

// Fixture describes the instance and Agent a skill check runs against.
type Fixture struct {
	BaseURL, AgentID, Token, Workdir, SkillDir, ContextKey, Instructions, Message string
	CommandDirectory                                                              string
}

// Result is what a skill check writes to its output file.
type Result struct {
	Runtime string `json:"runtime"`
	Version string `json:"version"`
	Text    string `json:"text"`
}

// Run sends the fixture message to a real runtime of the given kind and writes its answer to
// outputPath.
func Run(kind, fixturePath, outputPath string) error {
	if outputPath == "" {
		return fmt.Errorf("skill checks require a private --output file")
	}
	data, err := os.ReadFile(fixturePath)
	if err != nil {
		return err
	}
	var f Fixture
	if err = json.Unmarshal(data, &f); err != nil {
		return err
	}
	if !filepath.IsAbs(f.Workdir) || !filepath.IsAbs(f.SkillDir) || f.ContextKey == "" || f.Message == "" {
		return fmt.Errorf("skill fixture requires absolute directories, context key and message")
	}
	executable, err := exec.LookPath(kind)
	if err != nil {
		return err
	}
	sessions, err := store.OpenSessions(filepath.Join(f.Workdir, "native-sessions.json"))
	if err != nil {
		return err
	}
	agent := config.Agent{ID: f.AgentID, Runtime: kind, Executable: executable, Workdir: f.Workdir}
	userDir, err := skill.UserDir(kind, os.Getenv)
	if err != nil {
		return err
	}
	// The runtime discovers the staged skill exactly as it discovers an installed one.
	restore, err := skill.Temporarily(f.SkillDir, userDir)
	if err != nil {
		return err
	}
	defer func() { _ = restore() }()
	env := config.Environment(config.Config{BaseURL: f.BaseURL}, agent, f.Token)
	if f.CommandDirectory != "" {
		if !filepath.IsAbs(f.CommandDirectory) {
			return fmt.Errorf("command directory must be absolute")
		}
		env = append(env, "PATH="+f.CommandDirectory+string(os.PathListSeparator)+os.Getenv("PATH"))
	}
	stderr, err := os.OpenFile(outputPath+".stderr", os.O_WRONLY|os.O_CREATE|os.O_TRUNC, 0600)
	if err != nil {
		return err
	}
	defer stderr.Close()
	d, err := runtimes.New(native.Options{Agent: agent, Sessions: sessions, Environment: env, Stderr: stderr})
	if err != nil {
		return err
	}
	// Best-effort shutdown; the process is exiting.
	defer func() { _ = d.Stop(context.Background()) }()
	ctx, cancel := context.WithTimeout(context.Background(), 12*time.Minute)
	defer cancel()
	info, err := d.Start(ctx)
	if err != nil {
		return fmt.Errorf("skill runtime startup failed")
	}
	session, err := d.OpenSession(ctx, f.ContextKey, "full")
	if err != nil {
		return fmt.Errorf("skill session initialization failed")
	}
	events := make(chan driver.Event, 64)
	go func() {
		for {
			select {
			case <-ctx.Done():
				return
			case <-events:
			}
		}
	}()
	// Like a platform turn, the fixture's rules travel in the message itself.
	message := f.Message
	if f.Instructions != "" {
		message = f.Instructions + "\n\n" + message
	}
	out, err := session.Run(ctx, driver.Input{Message: message}, events)
	if err != nil {
		return errors.Join(fmt.Errorf("skill runtime turn failed"), store.AtomicWrite(outputPath+".error", []byte(err.Error()), 0600))
	}
	data, err = json.MarshalIndent(Result{Runtime: kind, Version: info.Version, Text: out.Text}, "", "  ")
	if err != nil {
		return err
	}
	return store.AtomicWrite(outputPath, append(data, '\n'), 0600)
}
