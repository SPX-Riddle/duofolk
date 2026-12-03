package service

import (
	"context"
	"fmt"
	"os"
	"path/filepath"
	"strconv"
	"strings"

	"github.com/SPX-Riddle/duofolk/connector/internal/store"
)

func unitQuote(value string) string { return strconv.Quote(strings.ReplaceAll(value, "%", "%%")) }
func (m Manager) definition() []byte {
	var b strings.Builder
	b.WriteString("[Unit]\nDescription=duofolk connector\nAfter=network-online.target\n\n[Service]\nType=simple\n")
	for _, key := range []string{"PATH", "HOME", "DUOFOLK_HOME"} {
		b.WriteString("Environment=" + unitQuote(key+"="+m.Environment[key]) + "\n")
	}
	b.WriteString(
		"ExecStart=" + unitQuote(
			m.Executable,
		) + " service run\nRestart=on-failure\nRestartSec=10\nKillMode=control-group\nTimeoutStopSec=50\n\n[Install]\nWantedBy=default.target\n",
	)
	return []byte(b.String())
}
func (m Manager) path() string {
	if os.Geteuid() == 0 {
		return "/etc/systemd/system/duofolk.service"
	}
	return filepath.Join(m.Environment["HOME"], ".config", "systemd", "user", "duofolk.service")
}
func (m Manager) systemctl(ctx context.Context, args ...string) error {
	if os.Geteuid() != 0 {
		args = append([]string{"--user"}, args...)
	}
	return m.command(ctx, "systemctl", args...)
}

// Install registers the service with systemd.
func (m Manager) Install(ctx context.Context) error {
	if err := m.SaveEnvironment(); err != nil {
		return err
	}
	if _, err := os.Stat("/run/systemd/system"); err != nil && m.Run == nil {
		return fmt.Errorf("systemd is unavailable; use duofolk service run with your process supervisor")
	}
	if err := store.AtomicWrite(m.path(), m.definition(), 0600); err != nil {
		return err
	}
	if err := m.systemctl(ctx, "daemon-reload"); err != nil {
		return err
	}
	return m.systemctl(ctx, "enable", "duofolk.service")
}

// Start starts the service.
func (m Manager) Start(ctx context.Context) error {
	return m.systemctl(ctx, "start", "duofolk.service")
}

// Stop stops the service.
func (m Manager) Stop(ctx context.Context) error { return m.systemctl(ctx, "stop", "duofolk.service") }

// Restart stops and starts the service.
func (m Manager) Restart(ctx context.Context) error {
	return m.systemctl(ctx, "restart", "duofolk.service")
}

// Uninstall removes the service from systemd.
func (m Manager) Uninstall(ctx context.Context) error {
	if err := m.systemctl(ctx, "disable", "--now", "duofolk.service"); err != nil {
		return err
	}
	err := os.Remove(m.path())
	if err != nil && !os.IsNotExist(err) {
		return err
	}
	return m.systemctl(ctx, "daemon-reload")
}

// OneShot runs the connector with args once as a job named id, outside the service process tree.
func (m Manager) OneShot(ctx context.Context, id string, args []string) error {
	command := []string{"--collect", "--unit=duofolk-" + id}
	if os.Geteuid() != 0 {
		command = append(command, "--user")
	}
	for _, key := range []string{"PATH", "HOME", "DUOFOLK_HOME"} {
		command = append(command, "--setenv="+key+"="+m.Environment[key])
	}
	command = append(command, "--", m.Executable)
	command = append(command, args...)
	return m.command(ctx, "systemd-run", command...)
}

// CleanupJob removes the one-shot job id.
func (m Manager) CleanupJob(context.Context, string) error { return nil }
