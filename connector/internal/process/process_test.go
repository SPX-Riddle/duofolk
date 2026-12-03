package process

import (
	"context"
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"testing"
	"time"
)

func TestProcessTreeFixture(t *testing.T) {
	stage := os.Getenv("DUOFOLK_PROCESS_FIXTURE")
	if stage == "" {
		return
	}
	if stage == "child" {
		file, err := os.OpenFile(os.Getenv("DUOFOLK_PROCESS_MARKER"), os.O_CREATE|os.O_APPEND|os.O_WRONLY, 0600)
		if err != nil {
			os.Exit(2)
		}
		defer file.Close()
		for {
			_, _ = file.Write([]byte("active\n"))
			time.Sleep(10 * time.Millisecond)
		}
	}
	exe, err := os.Executable()
	if err != nil {
		os.Exit(2)
	}
	cmd := exec.Command(exe, "-test.run=^TestProcessTreeFixture$")
	cmd.Env = append(os.Environ(), "DUOFOLK_PROCESS_FIXTURE=child")
	cmd.Stdout = os.Stdout
	cmd.Stderr = os.Stderr
	if err = cmd.Start(); err != nil {
		os.Exit(2)
	}
	deadline := time.Now().Add(5 * time.Second)
	for time.Now().Before(deadline) {
		if _, err = os.Stat(os.Getenv("DUOFOLK_PROCESS_MARKER")); err == nil {
			break
		}
		time.Sleep(10 * time.Millisecond)
	}
	fmt.Println("child-started")
	if stage == "parent-exits" {
		os.Exit(0)
	}
	time.Sleep(time.Hour)
}

func TestProcessTreeEndsOnParentExitAndExplicitClose(t *testing.T) {
	for _, stage := range []string{"parent-exits", "parent-waits"} {
		t.Run(stage, func(t *testing.T) {
			exe, err := os.Executable()
			if err != nil {
				t.Fatal(err)
			}
			marker := filepath.Join(t.TempDir(), "heartbeat")
			p, err := Start(context.Background(), exe, []string{"-test.run=^TestProcessTreeFixture$"},
				append(os.Environ(), "DUOFOLK_PROCESS_FIXTURE="+stage, "DUOFOLK_PROCESS_MARKER="+marker), t.TempDir(), io.Discard)
			if err != nil {
				t.Fatal(err)
			}
			defer func() { _ = p.Close() }()
			select {
			case line := <-p.Lines:
				if string(line) != "child-started" {
					t.Fatal("lost final parent output", string(line))
				}
			case <-time.After(5 * time.Second):
				t.Fatal("child did not start")
			}
			if stage == "parent-waits" {
				if err = p.Close(); err != nil {
					t.Fatal(err)
				}
			}
			select {
			case <-p.Done:
			case <-time.After(5 * time.Second):
				t.Fatal("descendant stdout kept exited runtime alive")
			}
			before, err := os.Stat(marker)
			if err != nil {
				t.Fatal(err)
			}
			time.Sleep(100 * time.Millisecond)
			after, err := os.Stat(marker)
			if err != nil || before.Size() != after.Size() {
				t.Fatal("runtime left a running child")
			}
		})
	}
}
