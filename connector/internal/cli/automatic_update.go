package cli

import (
	"context"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"runtime"

	"github.com/SPX-Riddle/duofolk/connector/internal/buildinfo"
	"github.com/SPX-Riddle/duofolk/connector/internal/config"
	"github.com/SPX-Riddle/duofolk/connector/internal/control"
	"github.com/SPX-Riddle/duofolk/connector/internal/daemon"
	"github.com/SPX-Riddle/duofolk/connector/internal/driver/native"
	"github.com/SPX-Riddle/duofolk/connector/internal/store"
	"github.com/SPX-Riddle/duofolk/connector/internal/update"
)

// stageAutomaticUpdate verifies all artifacts before handing an immutable plan to the supervisor.
func stageAutomaticUpdate(ctx context.Context, home string) (bool, error) {
	c, err := config.Load(home)
	if err != nil || !c.AutoUpdate {
		return false, err
	}
	keys, err := update.TrustedKeys()
	if err != nil {
		return false, err
	}
	client := update.Client{BaseURL: c.BaseURL, Keys: keys}
	manifest, rawManifest, signature, err := client.SignedManifest(ctx)
	if err != nil {
		return false, err
	}
	if native.Compare(manifest.Version, buildinfo.Version) <= 0 {
		return false, nil
	}
	var bad map[string]string
	b, _ := os.ReadFile(filepath.Join(home, "update", "bad-versions.json"))
	if len(b) > 0 {
		if err = json.Unmarshal(b, &bad); err != nil {
			return false, err
		}
		if bad[manifest.Version] != "" {
			return false, nil
		}
	}
	artifact, ok := manifest.Connector[runtime.GOOS+"-"+runtime.GOARCH]
	if !ok {
		return false, fmt.Errorf("no signed artifact for this platform")
	}
	candidate := filepath.Join(home, "update", "candidate")
	if runtime.GOOS == "windows" {
		candidate += ".exe"
	}
	if err = client.Download(ctx, artifact, candidate); err != nil {
		return false, err
	}
	agents, err := config.Agents(home)
	if err != nil {
		return false, err
	}
	if err = downloadSkill(ctx, client, manifest.Skill, agents); err != nil {
		return false, err
	}
	exe, err := os.Executable()
	if err != nil {
		return false, err
	}
	plan := update.Plan{
		Manifest:     rawManifest,
		Signature:    signature,
		Version:      manifest.Version,
		Candidate:    candidate,
		Executable:   exe,
		Artifact:     artifact,
		OnlineAgents: []string{},
	}
	var status daemon.Status
	if control.Call(ctx, home, control.Request{Action: "status"}, &status) == nil {
		for _, a := range status.Agents {
			if a.Online {
				plan.OnlineAgents = append(plan.OnlineAgents, a.Agent.ID)
			}
		}
	}
	data, err := json.Marshal(plan)
	if err != nil {
		return false, err
	}
	if err = store.AtomicWrite(filepath.Join(home, "update", "plan.json"), data, 0600); err != nil {
		return false, err
	}
	return true, nil
}
