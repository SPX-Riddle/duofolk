package skill

import (
	"encoding/json"
	"os"
	"path/filepath"
	"time"

	"github.com/SPX-Riddle/duofolk/connector/internal/protocol"
	"github.com/SPX-Riddle/duofolk/connector/internal/store"
)

// releaseFile, inside an installed skill, records the release the skill came from. Every Agent
// whose runtime loads that directory reports the same release, the one actually installed.
const releaseFile = ".release.json"

// writeRelease records the release in a staged tree. A release without a valid time leaves no
// record, so the skill is reported without a release instead of with a wrong one.
func writeRelease(stage, publishedAt string) error {
	path := filepath.Join(stage, releaseFile)
	at, err := time.Parse(protocol.TimeFormat, publishedAt)
	if err != nil {
		return os.RemoveAll(path)
	}
	data, err := json.Marshal(protocol.SkillInfo{Name: Name, ReleasedAtMs: at.UnixMilli()})
	if err != nil {
		return err
	}
	return store.AtomicWrite(path, data, 0600)
}

// Installed returns the release of the skill installed in skillDir, or nil when the skill is
// missing, was installed without a release, or its record is invalid.
func Installed(skillDir string) *protocol.SkillInfo {
	if _, err := os.Stat(filepath.Join(skillDir, "SKILL.md")); err != nil {
		return nil
	}
	data, err := os.ReadFile(filepath.Join(skillDir, releaseFile))
	if err != nil {
		return nil
	}
	var info protocol.SkillInfo
	if json.Unmarshal(data, &info) != nil || info.Name != Name || info.ReleasedAtMs <= 0 {
		return nil
	}
	return &info
}
