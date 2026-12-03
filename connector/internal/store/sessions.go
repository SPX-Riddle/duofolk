package store

import (
	"encoding/json"
	"errors"
	"os"
	"sync"
)

// Mapping links a context key to the session of the runtime.
type Mapping struct {
	RuntimeKey string `json:"runtimeKey,omitempty"`
	ID         string `json:"id"`
}

// Sessions is the persistent map from context keys to runtime sessions.
type Sessions struct {
	mu      sync.Mutex
	path    string
	entries map[string]Mapping
}

// OpenSessions loads the mapping file at path; a missing file is an empty mapping.
func OpenSessions(path string) (*Sessions, error) {
	s := &Sessions{path: path, entries: map[string]Mapping{}}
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

// Get returns the mapping stored for key.
func (s *Sessions) Get(key string) (Mapping, bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	value, ok := s.entries[key]
	return value, ok
}

// Put stores value for key and saves the file; the in-memory map changes only if the save succeeds.
func (s *Sessions) Put(key string, value Mapping) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	next := make(map[string]Mapping, len(s.entries)+1)
	for k, v := range s.entries {
		next[k] = v
	}
	next[key] = value
	b, err := json.Marshal(next)
	if err != nil {
		return err
	}
	if err = AtomicWrite(s.path, b, 0600); err == nil {
		s.entries = next
	}
	return err
}

// Delete removes the mapping of key and saves the file.
func (s *Sessions) Delete(key string) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	if _, ok := s.entries[key]; !ok {
		return nil
	}
	next := make(map[string]Mapping, len(s.entries))
	for k, v := range s.entries {
		if k != key {
			next[k] = v
		}
	}
	b, err := json.Marshal(next)
	if err != nil {
		return err
	}
	if err = AtomicWrite(s.path, b, 0600); err == nil {
		s.entries = next
	}
	return err
}
