package store

import (
	"encoding/json"
	"errors"
	"os"
	"sync"
)

// Mapping links a context key to the session of the runtime.
type Mapping struct {
	// LastTurnID is the last completed Codex turn owned by this connector.
	LastTurnID string `json:"lastTurnId,omitempty"`
	RuntimeKey string `json:"runtimeKey,omitempty"`
	ID         string `json:"id"`
}

// Sessions is the persistent map from context keys to runtime sessions.
//
// Two locks keep a slow disk away from the drivers: mu covers the entries and the file write,
// and genMu covers only the generations, so Generation never waits for a write. A writer takes
// genMu inside mu to check its generation; nothing takes mu while it holds genMu.
type Sessions struct {
	mu      sync.Mutex
	path    string
	entries map[string]Mapping
	// written is the key generation each entry was stored in; Get ignores an older one.
	written map[string]uint64
	// Write saves the file; nil means AtomicWrite. Tests replace it to hold a write.
	Write func(path string, data []byte, perm os.FileMode) error

	genMu sync.Mutex
	// generations counts the Deletes of each key and epoch the Invalidates; see Generation.
	generations map[string]uint64
	epoch       uint64
}

// Generation identifies the life of one key's mapping that an open started in. Delete of the key
// and Invalidate each end it; see PutIf.
type Generation struct{ key, epoch uint64 }

// OpenSessions loads the mapping file at path; a missing file is an empty mapping.
func OpenSessions(path string) (*Sessions, error) {
	s := &Sessions{path: path, entries: map[string]Mapping{}, written: map[string]uint64{}, generations: map[string]uint64{}}
	b, err := os.ReadFile(path)
	if errors.Is(err, os.ErrNotExist) {
		return s, nil
	}
	if err != nil {
		return nil, err
	}
	if err = json.Unmarshal(b, &s.entries); err != nil {
		return nil, err
	}
	return s, nil
}

// Get returns the mapping stored for key. A mapping that a Delete has already ended counts as
// gone even while that Delete still waits to save the file, so an open after a Discard never
// resumes the discarded session.
func (s *Sessions) Get(key string) (Mapping, bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	value, ok := s.entries[key]
	if !ok || s.written[key] != s.keyGeneration(key) {
		return Mapping{}, false
	}
	return value, true
}

func (s *Sessions) keyGeneration(key string) uint64 {
	s.genMu.Lock()
	defer s.genMu.Unlock()
	return s.generations[key]
}

// Generation returns the current generation of key. It never waits for a file write.
func (s *Sessions) Generation(key string) Generation {
	s.genMu.Lock()
	defer s.genMu.Unlock()
	return Generation{key: s.generations[key], epoch: s.epoch}
}

func (s *Sessions) current(key string, g Generation) bool {
	s.genMu.Lock()
	defer s.genMu.Unlock()
	return s.generations[key] == g.key && s.epoch == g.epoch
}

// PutIf stores value for key like Put, but only while key is still in generation g. It reports
// whether it stored the value: an open that outlived a Delete of its key, or an Invalidate, must
// not bring its session back.
func (s *Sessions) PutIf(key string, value Mapping, g Generation) (bool, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if !s.current(key, g) {
		return false, nil
	}
	return true, s.putLocked(key, value, g.key)
}

// ReplaceIf writes a new checkpoint or branch only while the original mapping is current.
// An old worker must never replace a newer mapping or undo a discard.
func (s *Sessions) ReplaceIf(key string, previous, next Mapping, g Generation) (bool, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if !s.current(key, g) || s.entries[key] != previous || s.written[key] != g.key {
		return false, nil
	}
	return true, s.putLocked(key, next, g.key)
}

// Put stores value for key and saves the file; the in-memory map changes only if the save succeeds.
func (s *Sessions) Put(key string, value Mapping) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.putLocked(key, value, s.keyGeneration(key))
}

// putLocked stores value as written in generation, the one the writer was admitted under: a
// Delete that ended it during the write must still remove the value.
func (s *Sessions) putLocked(key string, value Mapping, generation uint64) error {
	next := make(map[string]Mapping, len(s.entries)+1)
	for k, v := range s.entries {
		next[k] = v
	}
	next[key] = value
	if err := s.save(next); err != nil {
		return err
	}
	s.written[key] = generation
	return nil
}

func (s *Sessions) save(next map[string]Mapping) error {
	b, err := json.Marshal(next)
	if err != nil {
		return err
	}
	write := s.Write
	if write == nil {
		write = AtomicWrite
	}
	if err = write(s.path, b, 0600); err == nil {
		s.entries = next
	}
	return err
}

// Delete removes the mapping of key and saves the file.
//
// Delete first ends the generation of key, without waiting for a write in progress, so an open
// that started before it cannot store its session afterwards, and Get stops returning the old
// mapping at once; see PutIf. A PutIf already writing finishes first, and Delete then removes what
// it wrote, but not a mapping an open of the new generation stored.
func (s *Sessions) Delete(key string) error {
	s.genMu.Lock()
	s.generations[key]++
	ended := s.generations[key]
	s.genMu.Unlock()
	s.mu.Lock()
	defer s.mu.Unlock()
	// An open that started after this Delete may have stored its session first; that one stays.
	if _, ok := s.entries[key]; !ok || s.written[key] >= ended {
		return nil
	}
	next := make(map[string]Mapping, len(s.entries))
	for k, v := range s.entries {
		if k != key {
			next[k] = v
		}
	}
	if err := s.save(next); err != nil {
		return err
	}
	delete(s.written, key)
	return nil
}

// Invalidate ends the generation of every key, so no open that started before it stores a session,
// and returns once a PutIf already writing has finished. The stored mappings stay: a driver that
// stops calls it, and the next start resumes the sessions it had.
func (s *Sessions) Invalidate() {
	s.genMu.Lock()
	s.epoch++
	s.genMu.Unlock()
	s.mu.Lock()
	//nolint:staticcheck // An empty critical section waits for the write in progress.
	s.mu.Unlock()
}
