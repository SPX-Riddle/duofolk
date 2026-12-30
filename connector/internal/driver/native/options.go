package native

import (
	"context"
	"encoding/json"
	"errors"
	"io"
	"log/slog"
	"os/exec"
	"regexp"
	"strconv"
	"strings"
	"time"

	"github.com/SPX-Riddle/duofolk/connector/internal/catalog"
	"github.com/SPX-Riddle/duofolk/connector/internal/config"
	"github.com/SPX-Riddle/duofolk/connector/internal/driver"
	"github.com/SPX-Riddle/duofolk/connector/internal/process"
	"github.com/SPX-Riddle/duofolk/connector/internal/protocol"
	"github.com/SPX-Riddle/duofolk/connector/internal/rpc"
	"github.com/SPX-Riddle/duofolk/connector/internal/store"
)

// stopConfirmWait is how long a driver waits for the runtime to end a stopped turn before it
// reports the stop as unconfirmed. Tests shorten it.
var stopConfirmWait = 5 * time.Second

// Options holds what every native driver needs to start a runtime.
type Options struct {
	Logger      *slog.Logger
	Agent       config.Agent
	Environment []string
	// DataDir is the Agent's private connector directory; only the test driver writes to it.
	DataDir  string
	Sessions *store.Sessions
	Stderr   io.Writer
	Trace    func(processID, direction string, frame []byte)
}

// Session snapshots should not retain the launch environment.
func (o Options) sessionOptions() Options {
	return Options{Logger: o.Logger, Sessions: o.Sessions, Agent: config.Agent{Runtime: o.Agent.Runtime, Workdir: o.Agent.Workdir}}
}

// Only fixed labels go to the service log. RPC errors can include prompts and paths.
func (o Options) recovery(reason, action string) {
	if o.Logger != nil {
		o.Logger.Info("native session recovery", "runtime", o.Agent.Runtime, "reason", reason, "action", action)
	}
}

func (o Options) start(ctx context.Context, args []string, env []string) (*process.Process, error) {
	var trace func(string, []byte)
	if o.Trace != nil {
		id := config.UUID()
		trace = func(direction string, frame []byte) { o.Trace(id, direction, frame) }
	}
	return process.StartObserved(ctx, o.Agent.Executable, args, env, o.Agent.Workdir, o.Stderr, trace)
}

// probeVersion is the version check the drivers run; tests replace it to count the calls.
var probeVersion = ProbeVersion

// startCache remembers a successful Start for one Agent configuration.
//
// The engine calls Start before every turn. The version and login checks start processes that
// take hundreds of milliseconds, so they run once per configuration; a failed Start is not
// cached, so the next turn checks again.
type startCache struct {
	agent config.Agent
	info  driver.Info
	ok    bool
}

// get returns the cached Info when it was produced for the same Agent.
func (c *startCache) get(agent config.Agent) (driver.Info, bool) {
	if !c.ok || c.agent != agent {
		return driver.Info{}, false
	}
	return c.info, true
}

// put stores the Info of a successful Start for agent.
func (c *startCache) put(agent config.Agent, info driver.Info) {
	c.agent, c.info, c.ok = agent, info, true
}

var versionPattern = regexp.MustCompile(`[0-9]+\.[0-9]+\.[0-9]+(?:-[A-Za-z0-9.]+)?`)

// ProbeVersion returns the version of the runtime executable when it can be read.
// Version output is informational; only an unresolvable executable blocks startup.
func ProbeVersion(ctx context.Context, kind, executable string) (string, error) {
	runtime, ok := catalog.Lookup(kind)
	if !ok {
		return "", protocol.Fail("UNSUPPORTED_RUNTIME", "unsupported runtime")
	}
	if _, err := exec.LookPath(executable); err != nil {
		return "", protocol.Fail("RUNTIME_NOT_FOUND", "runtime executable could not be resolved")
	}
	args := runtime.VersionArgs
	if len(args) == 0 {
		args = []string{"--version"}
	}
	cmd, err := process.Command(ctx, executable, args...)
	if err != nil {
		return "", protocol.Fail("RUNTIME_NOT_FOUND", "runtime executable could not be resolved")
	}
	b, err := cmd.Output()
	if err != nil {
		return "", nil
	}
	version := versionPattern.FindString(string(b))
	if version == "" {
		return "", nil
	}
	return version, nil
}

// Compare compares two versions: it returns a negative number if a is older than b, zero if equal and
// a positive number if newer.
func Compare(a, b string) int {
	parse := func(v string) ([3]int, string, bool) {
		var numbers [3]int
		v = strings.TrimPrefix(v, "v")
		v, _, _ = strings.Cut(v, "+")
		base, pre, _ := strings.Cut(v, "-")
		parts := strings.Split(base, ".")
		if len(parts) != 3 {
			return numbers, pre, false
		}
		for i, part := range parts {
			n, err := strconv.Atoi(part)
			if err != nil || n < 0 {
				return numbers, pre, false
			}
			numbers[i] = n
		}
		return numbers, pre, true
	}
	x, xpre, xok := parse(a)
	y, ypre, yok := parse(b)
	if !xok && !yok {
		return 0
	}
	if !xok {
		return -1
	}
	if !yok {
		return 1
	}
	for i := range x {
		if x[i] < y[i] {
			return -1
		}
		if x[i] > y[i] {
			return 1
		}
	}
	if xpre == ypre {
		return 0
	}
	if xpre == "" {
		return 1
	}
	if ypre == "" {
		return -1
	}
	xp, yp := strings.Split(xpre, "."), strings.Split(ypre, ".")
	for i := 0; i < min(len(xp), len(yp)); i++ {
		if xp[i] == yp[i] {
			continue
		}
		xn, xe := strconv.Atoi(xp[i])
		yn, ye := strconv.Atoi(yp[i])
		if xe == nil && ye == nil {
			if xn < yn {
				return -1
			}
			return 1
		}
		if xe == nil {
			return -1
		}
		if ye == nil {
			return 1
		}
		return strings.Compare(xp[i], yp[i])
	}
	if len(xp) < len(yp) {
		return -1
	}
	return 1
}

// RuntimeRejected reports whether the runtime itself answered a session
// request with an error. Such a session is treated as unrecoverable; a missing
// answer (process exit, timeout, cancellation) is not.
func RuntimeRejected(err error) bool {
	var rejected *rpc.Error
	return errors.As(err, &rejected)
}

// lenient decodes a field of a runtime event. A missing or malformed field leaves the zero value,
// and the callers skip events they do not recognize.
func lenient(raw json.RawMessage, v any) { _ = json.Unmarshal(raw, v) }
