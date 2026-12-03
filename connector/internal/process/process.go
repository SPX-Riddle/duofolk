package process

import (
	"bufio"
	"context"
	"errors"
	"io"
	"os"
	"os/exec"
	"runtime"
	"strings"
	"sync"
	"time"
)

// MaxLine is the longest line read from a process.
const MaxLine = 24 << 20

// Process owns one child tree. Output channels are bounded; a stalled consumer fails the child.
type Process struct {
	cmd       *exec.Cmd
	stdin     io.WriteCloser
	mu        sync.Mutex
	Lines     chan []byte
	Done      chan struct{}
	err       error
	closeOnce sync.Once
	cleanup   func()
	trace     func(string, []byte)
}

// Start runs exe with args and delivers its output lines on the Lines channel of the result.
func Start(ctx context.Context, exe string, args, env []string, cwd string, stderr io.Writer) (*Process, error) {
	return StartObserved(ctx, exe, args, env, cwd, stderr, nil)
}

// StartObserved is used by opt-in compatibility recording. Ordinary runtime
// launches have no observer and never record protocol bodies.
func StartObserved(
	ctx context.Context,
	exe string,
	args, env []string,
	cwd string,
	stderr io.Writer,
	trace func(string, []byte),
) (*Process, error) {
	if runtime.GOOS == "windows" && (strings.HasSuffix(strings.ToLower(exe), ".cmd") || strings.HasSuffix(strings.ToLower(exe), ".bat")) {
		resolved, arguments, err := ResolveNPMShim(exe, args)
		if err != nil {
			return nil, err
		}
		exe, args = resolved, arguments
	}
	cmd := exec.Command(exe, args...)
	cmd.Dir = cwd
	cmd.Env = env
	configure(cmd)
	input, err := cmd.StdinPipe()
	if err != nil {
		return nil, err
	}
	// Own the pipe outside exec.Cmd. Wait must be able to observe the parent
	// exit and kill descendants even when a child still holds stdout open.
	output, outputWriter, err := os.Pipe()
	if err != nil {
		_ = input.Close()
		return nil, err
	}
	cmd.Stdout = outputWriter
	errorOutput, errorWriter, err := os.Pipe()
	if err != nil {
		_ = input.Close()
		_ = output.Close()
		_ = outputWriter.Close()
		return nil, err
	}
	cmd.Stderr = errorWriter
	p := &Process{cmd: cmd, stdin: input, Lines: make(chan []byte, 256), Done: make(chan struct{}), trace: trace}
	if err = cmd.Start(); err != nil {
		_ = input.Close()
		_ = output.Close()
		_ = outputWriter.Close()
		_ = errorOutput.Close()
		_ = errorWriter.Close()
		return nil, err
	}
	_ = outputWriter.Close()
	_ = errorWriter.Close()
	p.cleanup, err = attach(cmd)
	if err != nil {
		_ = cmd.Process.Kill()
		_ = cmd.Wait()
		_ = output.Close()
		_ = input.Close()
		_ = errorOutput.Close()
		return nil, err
	}
	waited := make(chan struct{})
	stderrDone := make(chan struct{})
	if stderr == nil {
		stderr = io.Discard
	}
	go func() {
		defer close(stderrDone)
		defer errorOutput.Close()
		_, _ = io.Copy(stderr, errorOutput)
	}()
	var waitErr error
	go func() {
		waitErr = cmd.Wait()
		p.closeOnce.Do(func() {
			if p.cleanup != nil {
				p.cleanup()
			}
		})
		close(waited)
	}()
	go func() {
		defer output.Close()
		scanner := bufio.NewScanner(output)
		scanner.Buffer(make([]byte, 65536), MaxLine)
		for scanner.Scan() {
			line := append([]byte(nil), scanner.Bytes()...)
			if p.trace != nil {
				p.trace("output", line)
			}
			select {
			case p.Lines <- line:
			case <-ctx.Done():
				p.Kill()
			default:
				p.Kill()
			}
		}
		scanErr := scanner.Err()
		if scanErr != nil {
			p.Kill()
		}
		<-waited
		<-stderrDone
		p.mu.Lock()
		p.err = errors.Join(scanErr, waitErr)
		p.mu.Unlock()
		close(p.Lines)
		close(p.Done)
	}()
	go func() {
		select {
		case <-ctx.Done():
			p.Kill()
		case <-p.Done:
		}
	}()
	return p, nil
}
func (p *Process) Write(b []byte) error {
	p.mu.Lock()
	defer p.mu.Unlock()
	if p.trace != nil {
		p.trace("input", b)
	}
	_, err := p.stdin.Write(append(b, '\n'))
	return err
}

// Err returns the error the process ended with.
func (p *Process) Err() error { p.mu.Lock(); defer p.mu.Unlock(); return p.err }

// Kill ends the process and its children.
func (p *Process) Kill() {
	p.closeOnce.Do(func() {
		if p.cleanup != nil {
			p.cleanup()
		}
		kill(p.cmd)
	})
}

// Close kills the process and waits up to five seconds for it to end.
func (p *Process) Close() error {
	p.Kill()
	select {
	case <-p.Done:
		return nil
	case <-time.After(5 * time.Second):
		return context.DeadlineExceeded
	}
}

// Command returns exec.CommandContext for exe, resolving Windows npm shims.
func Command(ctx context.Context, exe string, args ...string) (*exec.Cmd, error) {
	if runtime.GOOS == "windows" && (strings.HasSuffix(strings.ToLower(exe), ".cmd") || strings.HasSuffix(strings.ToLower(exe), ".bat")) {
		resolved, arguments, err := ResolveNPMShim(exe, args)
		if err != nil {
			return nil, err
		}
		exe, args = resolved, arguments
	}
	return exec.CommandContext(ctx, exe, args...), nil
}
