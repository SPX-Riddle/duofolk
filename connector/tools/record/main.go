// Command record captures sanitized JSONL from synthetic compatibility sessions.
package main

import (
	"bufio"
	"encoding/json"
	"flag"
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"strings"
	"sync"
	"time"
)

type recorder struct {
	mu      sync.Mutex
	file    *os.File
	started time.Time
	home    string
	tokens  *regexp.Regexp
}

func (r *recorder) write(direction string, line []byte) {
	var value any
	if json.Unmarshal(line, &value) != nil {
		return
	}
	r.mu.Lock()
	defer r.mu.Unlock()
	_ = json.NewEncoder(r.file).
		Encode(map[string]any{"milliseconds": time.Since(r.started).Milliseconds(), "direction": direction, "frame": r.clean(value, "")})
}
func (r *recorder) clean(value any, key string) any {
	lower := strings.ToLower(key)
	if strings.Contains(lower, "token") || strings.Contains(lower, "password") || strings.Contains(lower, "secret") ||
		strings.Contains(lower, "api_key") {
		return "[redacted]"
	}
	switch v := value.(type) {
	case map[string]any:
		out := map[string]any{}
		for key, item := range v {
			out[key] = r.clean(item, key)
		}
		return out
	case []any:
		for i, item := range v {
			v[i] = r.clean(item, key)
		}
		return v
	case string:
		v = r.tokens.ReplaceAllString(v, "[credential]")
		if r.home != "" {
			v = strings.ReplaceAll(v, r.home, "<home>")
		}
		if filepath.IsAbs(v) {
			return "<path>/" + filepath.Base(v)
		}
		return v
	default:
		return value
	}
}
func main() {
	output := flag.String("output", "", "sanitized JSONL recording file")
	flag.Parse()
	if *output == "" || len(flag.Args()) == 0 {
		panic("usage: record --output fixture.jsonl -- executable args...")
	}
	file, err := os.OpenFile(*output, os.O_CREATE|os.O_EXCL|os.O_WRONLY, 0600)
	must(err)
	defer file.Close()
	home, _ := os.UserHomeDir()
	r := &recorder{file: file, started: time.Now(), home: home, tokens: regexp.MustCompile(`(?:dfa_|dfc_)[A-Za-z0-9_-]+`)}
	cmd := exec.Command(flag.Arg(0), flag.Args()[1:]...)
	input, err := cmd.StdinPipe()
	must(err)
	outputPipe, err := cmd.StdoutPipe()
	must(err)
	cmd.Stderr = os.Stderr
	must(cmd.Start())
	go func() {
		scanner := bufio.NewScanner(os.Stdin)
		scanner.Buffer(make([]byte, 65536), 24<<20)
		for scanner.Scan() {
			b := append([]byte{}, scanner.Bytes()...)
			r.write("input", b)
			_, _ = input.Write(append(b, '\n'))
		}
		_ = input.Close()
	}()
	scanner := bufio.NewScanner(outputPipe)
	scanner.Buffer(make([]byte, 65536), 24<<20)
	for scanner.Scan() {
		line := scanner.Bytes()
		r.write("output", line)
		fmt.Println(string(line))
	}
	must(scanner.Err())
	must(cmd.Wait())
}
func must(err error) {
	if err != nil {
		panic(err)
	}
}
