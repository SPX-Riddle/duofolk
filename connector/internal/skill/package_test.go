package skill

import (
	"archive/tar"
	"compress/gzip"
	"os"
	"path/filepath"
	"testing"
)

func TestPublishedSkillLayoutInstallsEveryReferenceAndReplacesOldFiles(t *testing.T) {
	source := filepath.Join("..", "..", "..", "skill")
	files := []string{"SKILL.md", "references/http.md", "references/messages.md", "references/friends.md", "references/connector.md"}
	archivePath := filepath.Join(t.TempDir(), "skill.tar.gz")
	output, err := os.Create(archivePath)
	if err != nil {
		t.Fatal(err)
	}
	gzipWriter := gzip.NewWriter(output)
	writer := tar.NewWriter(gzipWriter)
	for _, name := range files {
		data, err := os.ReadFile(filepath.Join(source, name))
		if err != nil {
			t.Fatal(err)
		}
		if err := writer.WriteHeader(&tar.Header{Name: "duofolk/" + name, Mode: 0600, Size: int64(len(data))}); err != nil {
			t.Fatal(err)
		}
		if _, err := writer.Write(data); err != nil {
			t.Fatal(err)
		}
	}
	for _, close := range []func() error{writer.Close, gzipWriter.Close, output.Close} {
		if err := close(); err != nil {
			t.Fatal(err)
		}
	}
	destination := filepath.Join(t.TempDir(), "duofolk")
	if err := os.MkdirAll(destination, 0700); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(destination, "obsolete.md"), []byte("previous release"), 0600); err != nil {
		t.Fatal(err)
	}
	if err := Install(archivePath, destination); err != nil {
		t.Fatal(err)
	}
	if _, err := os.Stat(filepath.Join(destination, "obsolete.md")); !os.IsNotExist(err) {
		t.Fatal("update retained an obsolete instruction file")
	}
	for _, name := range files {
		expected, err := os.ReadFile(filepath.Join(source, name))
		if err != nil {
			t.Fatal(err)
		}
		actual, err := os.ReadFile(filepath.Join(destination, name))
		if err != nil || string(actual) != string(expected) {
			t.Fatalf("published reference changed or missing: %s", name)
		}
	}
}
