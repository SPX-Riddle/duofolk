package store

import (
	"os"
	"path/filepath"
	"sync/atomic"
	"testing"
	"time"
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

// A Delete that waits for a write in progress already hides the old mapping, and it never
// removes a mapping that an open of the new generation stored before it got to save.
func TestDeleteHidesTheOldMappingAtOnceAndKeepsANewerOne(t *testing.T) {
	path := filepath.Join(t.TempDir(), "sessions.json")
	s, err := OpenSessions(path)
	if err != nil {
		t.Fatal(err)
	}
	old := s.Generation("key")
	if err = s.Put("key", Mapping{ID: "old"}); err != nil {
		t.Fatal(err)
	}
	writing, release := make(chan struct{}), make(chan struct{})
	var held atomic.Bool
	held.Store(true)
	s.Write = func(path string, data []byte, perm os.FileMode) error {
		if held.CompareAndSwap(true, false) {
			close(writing)
			<-release
		}
		return AtomicWrite(path, data, perm)
	}
	// An open of the old generation is writing when the Delete starts.
	done := make(chan bool, 1)
	go func() { stored, _ := s.PutIf("key", Mapping{ID: "late"}, old); done <- stored }()
	<-writing
	deleted := make(chan error, 1)
	go func() { deleted <- s.Delete("key") }()
	for s.Generation("key") == old {
		time.Sleep(time.Millisecond)
	}
	close(release)
	<-done
	if err = <-deleted; err != nil {
		t.Fatal(err)
	}
	if m, ok := s.Get("key"); ok {
		t.Fatal("the deleted generation's mapping is still returned", m)
	}
	// A newer open stores its mapping; a Delete of the old generation would not remove it.
	if stored, err := s.PutIf("key", Mapping{ID: "new"}, s.Generation("key")); err != nil || !stored {
		t.Fatal(stored, err)
	}
	reopened, err := OpenSessions(path)
	if err != nil {
		t.Fatal(err)
	}
	if m, ok := reopened.Get("key"); !ok || m.ID != "new" {
		t.Fatal(m, ok)
	}
}
