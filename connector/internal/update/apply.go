// Package update verifies signed releases and installs them with a rollback.
package update

import (
	"context"
	"crypto/ed25519"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"runtime"
	"time"

	"github.com/SPX-Riddle/duofolk/connector/internal/protocol"
	"github.com/SPX-Riddle/duofolk/connector/internal/store"
)

// Plan describes a verified update that is ready to be installed.
type Plan struct {
	Manifest     []byte   `json:"manifest"`
	Signature    []byte   `json:"signature"`
	Version      string   `json:"version"`
	Candidate    string   `json:"candidate"`
	Executable   string   `json:"executable"`
	Artifact     Artifact `json:"artifact"`
	OnlineAgents []string `json:"onlineAgents"`
}

// Supervisor stops and starts the connector service.
type Supervisor interface {
	Stop(context.Context) error
	Start(context.Context) error
}

// ApplyOptions configures Apply.
type ApplyOptions struct {
	Home     string
	Service  Supervisor
	Healthy  func(context.Context, Plan) bool
	Timeout  time.Duration
	Interval time.Duration
}

// Apply runs only in an OS-managed one-shot job, outside the connector service's process tree.
func Apply(ctx context.Context, p Plan, o ApplyOptions) error {
	if o.Timeout == 0 {
		o.Timeout = 5 * time.Minute
	}
	if o.Interval == 0 {
		o.Interval = time.Second
	}
	if err := VerifyFile(p.Candidate, p.Artifact); err != nil {
		return err
	}
	if err := o.Service.Stop(ctx); err != nil {
		return err
	}
	// Every failure before the swap leaves the old binary in place, so restart it and report both errors.
	restart := func(cause error) error { return errors.Join(cause, o.Service.Start(ctx)) }
	previous := p.Executable + ".prev"
	if err := os.Remove(previous); err != nil && !os.IsNotExist(err) {
		return restart(err)
	}
	if err := os.Rename(p.Executable, previous); err != nil {
		return restart(err)
	}
	rollback := func(cause error) error {
		rollbackCtx, cancel := context.WithTimeout(context.Background(), time.Minute)
		defer cancel()
		// The service may already be stopped, and a failed Remove surfaces in the Rename below.
		_ = o.Service.Stop(rollbackCtx)
		_ = os.Remove(p.Executable)
		if err := os.Rename(previous, p.Executable); err != nil {
			return fmt.Errorf("update failed and rollback failed: %w", err)
		}
		restartErr := o.Service.Start(rollbackCtx)
		badPath := filepath.Join(o.Home, "update", "bad-versions.json")
		var bad map[string]string
		// A missing or damaged ledger starts over.
		if b, err := os.ReadFile(badPath); err == nil && json.Unmarshal(b, &bad) != nil {
			bad = nil
		}
		if bad == nil {
			bad = map[string]string{}
		}
		bad[p.Version] = time.Now().UTC().Format(protocol.TimeFormat)
		b, err := json.Marshal(bad)
		if err == nil {
			err = store.AtomicWrite(badPath, b, 0600)
		}
		recorded := errors.Join(err, recordUpdate(o.Home, p.Version, "rolledBack"))
		if restartErr != nil {
			return errors.Join(fmt.Errorf("rollback restored binary but service restart failed: %w", restartErr), recorded)
		}
		return errors.Join(fmt.Errorf("update rolled back: %w", cause), recorded)
	}
	if err := copyBinary(p.Candidate, p.Executable); err != nil {
		return rollback(err)
	}
	if err := o.Service.Start(ctx); err != nil {
		return rollback(err)
	}
	deadline, cancel := context.WithTimeout(ctx, o.Timeout)
	defer cancel()
	ticker := time.NewTicker(o.Interval)
	defer ticker.Stop()
	for {
		if o.Healthy(deadline, p) {
			return recordUpdate(o.Home, p.Version, "completed")
		}
		select {
		case <-deadline.Done():
			return rollback(fmt.Errorf("updated service did not become healthy"))
		case <-ticker.C:
		}
	}
}
func copyBinary(source, target string) error {
	b, err := os.ReadFile(source)
	if err != nil {
		return err
	}
	return store.AtomicWrite(target, b, 0700)
}
func recordUpdate(home, version, state string) error {
	b, err := json.Marshal(
		map[string]string{"version": version, "state": state, "finishedAt": time.Now().UTC().Format(protocol.TimeFormat)},
	)
	if err != nil {
		return err
	}
	return store.AtomicWrite(filepath.Join(home, "update", "last.json"), b, 0600)
}

// Verify checks the signature of the manifest against keys.
func (p Plan) Verify(keys map[string]ed25519.PublicKey) error {
	manifest, err := Verify(p.Manifest, p.Signature, keys)
	if err != nil {
		return err
	}
	artifact, ok := manifest.Connector[runtime.GOOS+"-"+runtime.GOARCH]
	if !ok || manifest.Version != p.Version || artifact != p.Artifact {
		return fmt.Errorf("update plan differs from its signed manifest")
	}
	return VerifyFile(p.Candidate, artifact)
}
