package main

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestStructuralRecordingRemovesBodiesPathsAndAuthentication(t *testing.T) {
	path := filepath.Join(t.TempDir(), "trace.jsonl")
	r, err := newTraceRecorder(path)
	if err != nil {
		t.Fatal(err)
	}
	r.record(
		"private-process",
		"output",
		[]byte(
			`{"method":"item/completed","params":{"threadId":"private-thread","item":{"id":"private-item","type":"agentMessage","phase":"final_answer","text":"secret path /private/home and credential dfa_private"}},"account":{"email":"private@example.invalid","token":"secret"},"headers":{"Authorization":"secret"}}`,
		),
	)
	if err = r.file.Close(); err != nil {
		t.Fatal(err)
	}
	data, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	for _, forbidden := range []string{"private", "secret", "dfa_", "email", "Authorization"} {
		if strings.Contains(string(data), forbidden) {
			t.Fatal("recording leaked", forbidden)
		}
	}
	if !strings.Contains(string(data), "final_answer") || !strings.Contains(string(data), "recorded text") {
		t.Fatal("recording lost event structure")
	}
}
