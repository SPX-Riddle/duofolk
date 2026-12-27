package skill

import (
	"archive/tar"
	"compress/gzip"
	"os"
	"path/filepath"
	"testing"
	"time"
)

func skillArchive(t *testing.T, body string, withSkill bool) string {
	t.Helper()
	path := filepath.Join(t.TempDir(), "skill.tar.gz")
	f, err := os.Create(path)
	if err != nil {
		t.Fatal(err)
	}
	gz := gzip.NewWriter(f)
	w := tar.NewWriter(gz)
	name := "duofolk/SKILL.md"
	if !withSkill {
		name = "duofolk/README.md"
	}
	if err = w.WriteHeader(&tar.Header{Name: name, Mode: 0600, Size: int64(len(body))}); err != nil {
		t.Fatal(err)
	}
	if _, err = w.Write([]byte(body)); err != nil {
		t.Fatal(err)
	}
	for _, c := range []func() error{w.Close, gz.Close, f.Close} {
		if err = c(); err != nil {
			t.Fatal(err)
		}
	}
	return path
}

func releasedAt(published string) int64 {
	at, _ := time.Parse("2006-01-02 15:04:05", published)
	return at.UnixMilli()
}

// The installed tree carries its release: whoever loads the directory reports the release that
// is actually there. A failed update keeps both the old files and the old release.
func TestInstalledReleaseFollowsTheInstalledTree(t *testing.T) {
	dir := filepath.Join(t.TempDir(), Name)
	if Installed(dir) != nil {
		t.Fatal("a missing skill has no release")
	}
	if err := InstallRelease(skillArchive(t, "v1", true), dir, "2026-12-01 08:00:00"); err != nil {
		t.Fatal(err)
	}
	if info := Installed(dir); info == nil || info.Name != Name || info.ReleasedAtMs != releasedAt("2026-12-01 08:00:00") {
		t.Fatal(info)
	}
	if err := InstallRelease(skillArchive(t, "broken", false), dir, "2026-12-09 08:00:00"); err == nil {
		t.Fatal("an archive without SKILL.md was installed")
	}
	if info := Installed(dir); info == nil || info.ReleasedAtMs != releasedAt("2026-12-01 08:00:00") {
		t.Fatal("a failed update changed the reported release", info)
	}
	// An install without a known release time drops the old record with the old files.
	if err := InstallRelease(skillArchive(t, "v3", true), dir, ""); err != nil {
		t.Fatal(err)
	}
	if Installed(dir) != nil {
		t.Fatal("the release of the replaced files was kept")
	}
}

func TestInstalledReleaseIgnoresAMissingSkillOrAnInvalidRecord(t *testing.T) {
	dir := filepath.Join(t.TempDir(), Name)
	if err := InstallRelease(skillArchive(t, "v1", true), dir, "2026-12-01 08:00:00"); err != nil {
		t.Fatal(err)
	}
	for name, record := range map[string]string{
		"corrupt":    "{not json",
		"other name": `{"name":"other","releasedAtMs":1}`,
		"no time":    `{"name":"duofolk","releasedAtMs":0}`,
	} {
		if err := os.WriteFile(filepath.Join(dir, releaseFile), []byte(record), 0600); err != nil {
			t.Fatal(err)
		}
		if info := Installed(dir); info != nil {
			t.Fatal(name, info)
		}
	}
	if err := os.Remove(filepath.Join(dir, releaseFile)); err != nil {
		t.Fatal(err)
	}
	if Installed(dir) != nil {
		t.Fatal("a skill installed before releases were recorded has an unknown release")
	}
	if err := InstallRelease(skillArchive(t, "v1", true), dir, "2026-12-01 08:00:00"); err != nil {
		t.Fatal(err)
	}
	if err := os.Remove(filepath.Join(dir, "SKILL.md")); err != nil {
		t.Fatal(err)
	}
	if Installed(dir) != nil {
		t.Fatal("a deleted skill still reports a release")
	}
}
