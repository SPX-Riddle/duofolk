package store

import (
	"path/filepath"
	"testing"
)

func TestDeleteRemovesOneMappingFromTheFile(t *testing.T) {
	path := filepath.Join(t.TempDir(), "sessions.json")
	s, _ := OpenSessions(path)
	for _, key := range []string{"stopped", "other"} {
		if err := s.Put(key, Mapping{ID: key + "-session"}); err != nil {
			t.Fatal(err)
		}
	}
	if err := s.Delete("stopped"); err != nil {
		t.Fatal(err)
	}
	reloaded, err := OpenSessions(path)
	if err != nil {
		t.Fatal(err)
	}
	if _, ok := reloaded.Get("stopped"); ok {
		t.Fatal("the deleted mapping is still saved")
	}
	if m, ok := reloaded.Get("other"); !ok || m.ID != "other-session" {
		t.Fatal("another mapping was lost", m, ok)
	}
}
