package main

import (
	"encoding/json"
	"fmt"
	"os"
	"strings"
	"sync"
	"time"
)

// Record structure and ordering, not runtime bodies. Even synthetic sessions
// can receive account details, environment values or local paths at startup.
type traceRecorder struct {
	mu      sync.Mutex
	file    *os.File
	started time.Time
	ids     map[string]string
	text    int
	err     error
}

func newTraceRecorder(path string) (*traceRecorder, error) {
	file, err := os.OpenFile(path, os.O_CREATE|os.O_EXCL|os.O_WRONLY, 0600)
	if err != nil {
		return nil, err
	}
	return &traceRecorder{file: file, started: time.Now(), ids: map[string]string{}}, nil
}

func (r *traceRecorder) record(processID, direction string, raw []byte) {
	var frame map[string]any
	if json.Unmarshal(raw, &frame) != nil {
		return
	}
	r.mu.Lock()
	defer r.mu.Unlock()
	if r.err != nil {
		return
	}
	r.err = json.NewEncoder(r.file).Encode(map[string]any{
		"milliseconds": time.Since(r.started).Milliseconds(), "process": r.id(processID),
		"direction": direction, "frame": r.clean(frame, ""),
	})
}

func (r *traceRecorder) id(value string) string {
	if value == "" {
		return ""
	}
	if id := r.ids[value]; id != "" {
		return id
	}
	id := fmt.Sprintf("fixture-%d", len(r.ids)+1)
	r.ids[value] = id
	return id
}

var traceFields = fieldSet(
	"jsonrpc id method params result error code type subtype phase status stopReason sessionUpdate role decision kind command threadId sessionId session_id turnId itemId messageId request_id input prompt instructions developerInstructions approvalPolicy sandbox sandboxPolicy thread turn item update event assistantMessageEvent delta content content_block message model text thinking is_error errors success protocolVersion agentCapabilities loadSession promptCapabilities image sessionCapabilities resume capabilities modelId configOptions availableModes modes currentModeId options optionId outcome permissions scope answers",
)

var enumFields = fieldSet(
	"jsonrpc method type subtype phase status stopReason sessionUpdate role decision kind command approvalPolicy sandbox scope",
)
var idFields = fieldSet("id threadId sessionId session_id turnId itemId messageId request_id optionId")

func fieldSet(value string) map[string]bool {
	result := map[string]bool{}
	for _, key := range strings.Fields(value) {
		result[key] = true
	}
	return result
}

func (r *traceRecorder) clean(value any, key string) any {
	switch v := value.(type) {
	case map[string]any:
		out := map[string]any{}
		for name, child := range v {
			if traceFields[name] {
				out[name] = r.clean(child, name)
			}
		}
		return out
	case []any:
		out := make([]any, len(v))
		for i, child := range v {
			out[i] = r.clean(child, key)
		}
		return out
	case string:
		if enumFields[key] {
			return v
		}
		if idFields[key] {
			return r.id(v)
		}
		if key == "text" || key == "thinking" || key == "delta" || key == "result" {
			r.text++
			return fmt.Sprintf("recorded text %d", r.text)
		}
		return "[redacted]"
	default:
		return value
	}
}
