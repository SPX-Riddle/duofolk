package service

import (
	"context"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"syscall"

	"github.com/SPX-Riddle/duofolk/connector/internal/store"
	"golang.org/x/sys/windows"
)

func (m Manager) definition(args []string, login bool) ([]byte, error) {
	user, err := windows.GetCurrentProcessToken().GetTokenUser()
	if err != nil {
		return nil, err
	}
	var b strings.Builder
	b.WriteString(
		`<?xml version="1.0" encoding="UTF-8"?><Task version="1.4" xmlns="http://schemas.microsoft.com/windows/2004/02/mit/task"><Triggers>`,
	)
	if login {
		b.WriteString(`<LogonTrigger><Enabled>true</Enabled><UserId>` + user.User.Sid.String() + `</UserId></LogonTrigger>`)
	}
	b.WriteString(
		`</Triggers><Principals><Principal id="Author"><UserId>` + user.User.Sid.String() + `</UserId><LogonType>InteractiveToken</LogonType><RunLevel>LeastPrivilege</RunLevel></Principal></Principals><Settings><MultipleInstancesPolicy>IgnoreNew</MultipleInstancesPolicy><DisallowStartIfOnBatteries>false</DisallowStartIfOnBatteries><StopIfGoingOnBatteries>false</StopIfGoingOnBatteries><ExecutionTimeLimit>PT0S</ExecutionTimeLimit>`,
	)
	if login {
		b.WriteString(`<RestartOnFailure><Interval>PT1M</Interval><Count>3</Count></RestartOnFailure>`)
	}
	command := []string{}
	for _, arg := range args {
		command = append(command, syscall.EscapeArg(arg))
	}
	b.WriteString(
		`</Settings><Actions Context="Author"><Exec><Command>` + xmlText(
			m.Executable,
		) + `</Command><Arguments>` + xmlText(
			strings.Join(command, " "),
		) + `</Arguments></Exec></Actions></Task>`,
	)
	return []byte(b.String()), nil
}

// Install registers the service as a Task Scheduler task.
func (m Manager) Install(ctx context.Context) error {
	if err := m.SaveEnvironment(); err != nil {
		return err
	}
	args := []string{"service", "run", "--home", m.Home}
	data, err := m.definition(args, true)
	if err != nil {
		return err
	}
	path := filepath.Join(m.Home, "run", "service.xml")
	if err = store.AtomicWrite(path, data, 0600); err != nil {
		return err
	}
	return m.command(ctx, "schtasks", "/Create", "/TN", "duofolk", "/XML", path, "/F")
}

// Start starts the service.
func (m Manager) Start(ctx context.Context) error {
	return m.command(ctx, "schtasks", "/Run", "/TN", "duofolk")
}

// Stop stops the service.
func (m Manager) Stop(ctx context.Context) error {
	return m.command(ctx, "schtasks", "/End", "/TN", "duofolk")
}

// Restart stops and starts the service.
func (m Manager) Restart(ctx context.Context) error { _ = m.Stop(ctx); return m.Start(ctx) }

// Uninstall removes the Task Scheduler task.
func (m Manager) Uninstall(ctx context.Context) error {
	_ = m.Stop(ctx)
	return m.command(ctx, "schtasks", "/Delete", "/TN", "duofolk", "/F")
}

// OneShot runs the connector with args once as a job named id, outside the service process tree.
func (m Manager) OneShot(ctx context.Context, id string, args []string) error {
	if strings.ContainsAny(id, "/\\") {
		return fmt.Errorf("invalid task ID")
	}
	data, err := m.definition(append(args, "--home", m.Home), false)
	if err != nil {
		return err
	}
	path := filepath.Join(m.Home, "run", "task-"+id+".xml")
	if err = store.AtomicWrite(path, data, 0600); err != nil {
		return err
	}
	defer os.Remove(path)
	name := "duofolk-" + id
	if err = m.command(ctx, "schtasks", "/Create", "/TN", name, "/XML", path, "/F"); err != nil {
		return err
	}
	return m.command(ctx, "schtasks", "/Run", "/TN", name)
}

// CleanupJob removes the one-shot job id.
func (m Manager) CleanupJob(ctx context.Context, id string) error {
	return m.command(ctx, "schtasks", "/Delete", "/TN", "duofolk-"+id, "/F")
}
