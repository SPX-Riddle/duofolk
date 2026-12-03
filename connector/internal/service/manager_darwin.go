package service

import (
	"context"
	"fmt"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"time"

	"github.com/SPX-Riddle/duofolk/connector/internal/store"
)

func (m Manager) label() string {
	if m.Label != "" {
		return m.Label
	}
	return "org.duofolk.connector"
}

func (m Manager) definition(args []string, job string, keep bool) []byte {
	var b strings.Builder
	b.WriteString(
		`<?xml version="1.0" encoding="UTF-8"?><!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd"><plist version="1.0"><dict><key>Label</key><string>` + xmlText(
			job,
		) + `</string><key>ProgramArguments</key><array><string>` + xmlText(
			m.Executable,
		) + `</string>`,
	)
	for _, arg := range args {
		b.WriteString("<string>" + xmlText(arg) + "</string>")
	}
	b.WriteString(`</array><key>EnvironmentVariables</key><dict>`)
	for _, key := range []string{"PATH", "HOME", "DUOFOLK_HOME"} {
		b.WriteString("<key>" + key + "</key><string>" + xmlText(m.Environment[key]) + "</string>")
	}
	b.WriteString(`</dict><key>RunAtLoad</key><true/>`)
	if keep {
		b.WriteString(`<key>KeepAlive</key><dict><key>SuccessfulExit</key><false/></dict><key>ThrottleInterval</key><integer>10</integer>`)
	}
	b.WriteString("</dict></plist>")
	return []byte(b.String())
}
func (m Manager) path() string {
	return filepath.Join(m.Environment["HOME"], "Library", "LaunchAgents", m.label()+".plist")
}
func domain() string { return "gui/" + strconv.Itoa(os.Getuid()) }

// Install registers the service with launchd.
func (m Manager) Install(ctx context.Context) error {
	if err := m.SaveEnvironment(); err != nil {
		return err
	}
	if err := store.AtomicWrite(m.path(), m.definition([]string{"service", "run"}, m.label(), true), 0600); err != nil {
		return err
	}
	return nil
}

// Start starts the service.
func (m Manager) Start(ctx context.Context) error {
	if err := m.command(ctx, "launchctl", "print", domain()+"/"+m.label()); err == nil {
		return nil
	}
	return m.command(ctx, "launchctl", "bootstrap", domain(), m.path())
}

// Stop stops the service.
func (m Manager) Stop(ctx context.Context) error {
	if err := m.command(ctx, "launchctl", "print", domain()+"/"+m.label()); err != nil {
		return nil
	}
	if err := m.command(ctx, "launchctl", "bootout", domain()+"/"+m.label()); err != nil {
		return err
	}
	// bootout can return while the service is still being removed. Starting
	// during that window would mistake the old registration for a live service.
	wait, cancel := context.WithTimeout(ctx, 20*time.Second)
	defer cancel()
	for {
		if err := m.command(wait, "launchctl", "print", domain()+"/"+m.label()); err != nil {
			return wait.Err()
		}
		select {
		case <-wait.Done():
			return wait.Err()
		case <-time.After(50 * time.Millisecond):
		}
	}
}

// Restart stops and starts the service.
func (m Manager) Restart(ctx context.Context) error {
	if err := m.Stop(ctx); err != nil {
		return err
	}
	return m.Start(ctx)
}

// Uninstall removes the service from launchd.
func (m Manager) Uninstall(ctx context.Context) error {
	if err := m.Stop(ctx); err != nil {
		return err
	}
	err := os.Remove(m.path())
	if os.IsNotExist(err) {
		return nil
	}
	return err
}

// OneShot runs the connector with args once as a job named id, outside the service process tree.
func (m Manager) OneShot(ctx context.Context, id string, args []string) error {
	job := m.label() + "." + id
	path := filepath.Join(m.Environment["HOME"], "Library", "LaunchAgents", job+".plist")
	if strings.ContainsAny(id, "/\\") {
		return fmt.Errorf("invalid task ID")
	}
	if err := store.AtomicWrite(path, m.definition(args, job, false), 0600); err != nil {
		return err
	}
	return m.command(ctx, "launchctl", "bootstrap", domain(), path)
}

// CleanupJob removes the one-shot job id.
func (m Manager) CleanupJob(ctx context.Context, id string) error {
	if strings.ContainsAny(id, "/\\") || id == "" {
		return fmt.Errorf("invalid task ID")
	}
	job := m.label() + "." + id
	if err := os.Remove(filepath.Join(m.Environment["HOME"], "Library", "LaunchAgents", job+".plist")); err != nil && !os.IsNotExist(err) {
		return err
	}
	if m.command(ctx, "launchctl", "print", domain()+"/"+job) != nil {
		return nil
	}
	// Unregister last: when the job cleans up after itself, launchd terminates it here.
	return m.command(ctx, "launchctl", "bootout", domain()+"/"+job)
}
