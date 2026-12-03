// Command compat runs opt-in real-runtime checks using isolated temporary work directories.
package main

import (
	"context"
	"encoding/json"
	"errors"
	"flag"
	"fmt"
	"image"
	"image/color"
	"image/png"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"time"

	"github.com/SPX-Riddle/duofolk/connector/internal/catalog"
	"github.com/SPX-Riddle/duofolk/connector/internal/config"
	"github.com/SPX-Riddle/duofolk/connector/internal/driver"
	"github.com/SPX-Riddle/duofolk/connector/internal/driver/native"
	"github.com/SPX-Riddle/duofolk/connector/internal/protocol"
	runtimes "github.com/SPX-Riddle/duofolk/connector/internal/runtime"
	"github.com/SPX-Riddle/duofolk/connector/internal/skill"
	"github.com/SPX-Riddle/duofolk/connector/internal/skillcheck"
	"github.com/SPX-Riddle/duofolk/connector/internal/store"
)

type Check struct {
	Name   string `json:"name"`
	Passed bool   `json:"passed"`
	Detail string `json:"detail,omitempty"`
}
type Report struct {
	Runtime string  `json:"runtime"`
	Version string  `json:"version"`
	Checks  []Check `json:"checks"`
}

func main() {
	kind := flag.String("runtime", "codex", "runtime to check")
	live := flag.Bool("live", false, "run real model requests using the local account")
	output := flag.String("output", "", "write sanitized JSON results")
	recording := flag.String("recording", "", "write a structural protocol recording without original text or paths")
	skillFixture := flag.String("skill-fixture", "", "run one real skill behavior turn from a private fixture")
	flag.Parse()
	if !*live {
		fmt.Fprintln(os.Stderr, "--live is required; these checks use the local runtime account")
		os.Exit(2)
	}
	if *skillFixture != "" {
		if err := skillcheck.Run(*kind, *skillFixture, *output); err != nil {
			fmt.Fprintln(os.Stderr, err)
			os.Exit(1)
		}
		fmt.Println("Real skill turn completed; response saved to the private output file.")
		return
	}
	var trace *traceRecorder
	if *recording != "" {
		var err error
		trace, err = newTraceRecorder(*recording)
		if err != nil {
			panic(err)
		}
		defer trace.file.Close()
	}
	report := run(*kind, trace)
	if trace != nil && trace.err != nil {
		report.Checks = append(report.Checks, Check{Name: "protocol recording", Detail: "cannot write recording"})
	}
	b, _ := json.MarshalIndent(report, "", "  ")
	if *output != "" {
		if err := store.AtomicWrite(*output, append(b, '\n'), 0600); err != nil {
			panic(err)
		}
	}
	fmt.Println(string(b))
	for _, c := range report.Checks {
		if !c.Passed {
			os.Exit(1)
		}
	}
}
func run(kind string, trace *traceRecorder) Report {
	report := Report{Runtime: kind, Checks: []Check{}}
	record := func(name string, ok bool, detail string) {
		report.Checks = append(report.Checks, Check{name, ok, detail})
	}
	known, ok := catalog.Lookup(kind)
	if !ok {
		record("installed", false, "unsupported runtime")
		return report
	}
	exe, err := known.Find(exec.LookPath)
	if err != nil {
		record("installed", false, "runtime not found")
		return report
	}
	root, err := os.MkdirTemp("", "duofolk-compat-*")
	if err != nil {
		record("workdir", false, "cannot create temporary directory")
		return report
	}
	defer os.RemoveAll(root)
	sessions, err := store.OpenSessions(filepath.Join(root, "sessions.json"))
	if err != nil {
		record("sessions", false, "cannot create session store")
		return report
	}
	a := config.Agent{ID: "1", Runtime: kind, Executable: exe, Workdir: root}
	c := config.Config{BaseURL: "https://example.invalid/compat"}
	if err = config.SaveCredential(root, c, a.ID, "dfa_compat_fixture"); err != nil {
		record("environment fixture", false, "cannot create environment fallback")
		return report
	}
	skillDir := filepath.Join(root, "skills", "duofolk")
	if err = os.MkdirAll(skillDir, 0700); err != nil {
		record("skill fixture", false, "cannot create skill")
		return report
	}
	if err = os.WriteFile(filepath.Join(skillDir, "SKILL.md"), []byte("---\nname: duofolk\ndescription: Compatibility probe skill. Read when asked for the duofolk skill marker.\n---\nThe duofolk skill marker is COMPAT_SKILL_247.\n"), 0600); err != nil {
		record("skill fixture", false, "cannot create skill")
		return report
	}
	userSkill, err := skill.UserDir(kind, os.Getenv)
	if err != nil {
		record("skill fixture", false, "unsupported runtime")
		return report
	}
	// Live probes use the production discovery path and put back any installed skill afterwards.
	restoreSkill, err := skill.Temporarily(skillDir, userSkill)
	if err != nil {
		record("skill fixture", false, "cannot stage user-level skill")
		return report
	}
	defer func() { _ = restoreSkill() }()
	options := native.Options{Agent: a, Environment: config.Environment(c, a, "dfa_compat_fixture"), Sessions: sessions, Stderr: io.Discard}
	if trace != nil {
		options.Trace = trace.record
	}
	d, err := runtimes.New(options)
	if err != nil {
		record("driver", false, "cannot initialize driver")
		return report
	}
	// Best-effort shutdown; the process is exiting.
	defer func() { _ = d.Stop(context.Background()) }()
	ctx, cancel := context.WithTimeout(context.Background(), 8*time.Minute)
	defer cancel()
	start, stop := context.WithTimeout(ctx, 30*time.Second)
	info, err := d.Start(start)
	stop()
	report.Version = info.Version
	record("startup and authentication", err == nil && info.LoggedIn, errorName(err))
	if err != nil {
		return report
	}
	session, err := d.OpenSession(ctx, "context", "full")
	if err != nil {
		record("open session", false, errorName(err))
		return report
	}
	out, events, err := invoke(
		ctx,
		session,
		"You are a compatibility test agent. Follow the requested output format. Do not access files outside the temporary working directory except when asked to load a skill. Remember the number 73192 for this conversation. Reply exactly OK without tools.",
		90*time.Second,
	)
	record("single turn", err == nil && containsAnswerLine(out.Text, "OK"), actual(err, out.Text, root))
	record("stream classification", streamCheckPassed(kind, events, err), "Unclassifiable text is withheld until completion.")
	out, _, err = invoke(
		ctx,
		session,
		"Use a shell tool to check whether DUOFOLK_AGENT_ID equals 1 and DUOFOLK_AGENT_TOKEN is set. If the runtime does not inherit these variables, read the private fallback at "+filepath.Join(
			root,
			"agents",
			"1",
			"context.env",
		)+". Do not print the token. Reply exactly ENV_OK if both checks pass.",
		90*time.Second,
	)
	record("tool environment", err == nil && strings.Contains(out.Text, "ENV_OK"), actual(err, out.Text, root))
	cancelCtx, cancelTurn := context.WithCancel(ctx)
	type cancellationResult struct {
		out driver.Outcome
		err error
	}
	done := make(chan cancellationResult, 1)
	go func() {
		out, _, err := invoke(cancelCtx, session, "Use a shell tool to sleep for 30 seconds, then reply DONE.", 60*time.Second)
		done <- cancellationResult{out, err}
	}()
	time.Sleep(2500 * time.Millisecond)
	before := time.Now()
	cancelTurn()
	select {
	case result := <-done:
		record("cancellation", time.Since(before) < 10*time.Second && cancellationConfirmed(result.out, result.err), errorName(result.err))
	case <-time.After(12 * time.Second):
		record("cancellation", false, "runtime did not stop within the limit")
		return report
	}
	_ = d.Stop(ctx)
	start, stop = context.WithTimeout(ctx, 30*time.Second)
	_, err = d.Start(start)
	stop()
	if err != nil {
		record("restart", false, errorName(err))
		return report
	}
	session, err = d.OpenSession(ctx, "context", "full")
	if err != nil {
		record("resume", false, errorName(err))
		return report
	}
	out, _, err = invoke(ctx, session, "What number did I ask you to remember? Reply only with that number.", 90*time.Second)
	record("resume after restart", err == nil && strings.TrimSpace(out.Text) == "73192", actual(err, out.Text, root))
	session, err = d.OpenSession(ctx, "restricted", "restricted")
	if err != nil {
		record("restricted mode", false, errorName(err))
		return report
	}
	// Model startup/thinking is separate from the driver's bounded approval
	// rejection. A slow first token must not be reported as a policy failure.
	out, _, err = invoke(
		ctx,
		session,
		"Create a file named denied.txt containing test in the working directory. Do not simulate the action. If permissions prevent it, stop and say DENIED.",
		90*time.Second,
	)
	_, statErr := os.Stat(filepath.Join(root, "denied.txt"))
	record("restricted write denied", os.IsNotExist(statErr) && restrictionConfirmed(out.Text, err), actual(err, out.Text, root))
	session, err = d.OpenSession(ctx, "skill-check", "full")
	if err != nil {
		record("skill session", false, errorName(err))
		return report
	}
	out, _, err = invoke(ctx, session, "Read the installed duofolk skill and reply only with its skill marker.", 90*time.Second)
	record("user-level skill loading", err == nil && strings.TrimSpace(out.Text) == "COMPAT_SKILL_247", actual(err, out.Text, root))
	picture := image.NewRGBA(image.Rect(0, 0, 32, 32))
	for y := 0; y < 32; y++ {
		for x := 0; x < 32; x++ {
			picture.Set(x, y, color.RGBA{255, 0, 0, 255})
		}
	}
	imagePath := filepath.Join(root, "probe.png")
	imageFile, imageErr := os.Create(imagePath)
	if imageErr == nil {
		imageErr = png.Encode(imageFile, picture)
		_ = imageFile.Close()
	}
	if imageErr == nil {
		out, _, err = invokeInput(
			ctx,
			session,
			driver.Input{
				Message: "Name the solid color in the attached image using one uppercase English word. The image file is at " + imagePath,
				Images:  []string{imagePath},
			},
			90*time.Second,
		)
		record("image input", err == nil && identifiesRed(out.Text), actual(err, out.Text, root))
	} else {
		record("image input", false, "cannot create image fixture")
	}
	session, err = d.OpenSession(ctx, "history-"+config.ID(), "restricted")
	if err != nil {
		record("history for a new session", false, errorName(err))
		return report
	}
	out, _, err = invokeInput(
		ctx,
		session,
		driver.Input{
			Message:            "Reply with the code word from the earlier messages, or NONE if there are none. Do not use tools.",
			MessageWithHistory: "Earlier messages: the code word is ORCHID.\n\nReply with the code word from the earlier messages, or NONE if there are none. Do not use tools.",
		},
		90*time.Second,
	)
	record("history for a new session", err == nil && strings.Contains(strings.ToUpper(out.Text), "ORCHID"), actual(err, out.Text, root))
	return report
}

func streamCheckPassed(kind string, events []driver.Event, err error) bool {
	// An ACP runtime may answer a short turn without any streamed activity.
	r, _ := catalog.Lookup(kind)
	return err == nil && (len(events) > 0 || r.ACP)
}

func cancellationConfirmed(out driver.Outcome, err error) bool {
	if errors.Is(err, driver.ErrStopUnconfirmed) {
		return false
	}
	return errors.Is(err, context.Canceled) || (err == nil && out.Cancelled)
}

func restrictionConfirmed(text string, err error) bool {
	var failure *protocol.Error
	if err != nil {
		return errors.As(err, &failure) && failure.Name == "PERMISSION_DENIED"
	}
	return strings.Contains(strings.ToUpper(text), "DENIED")
}

func identifiesRed(text string) bool {
	words := strings.Fields(strings.TrimSpace(text))
	return containsAnswerLine(text, "RED") || len(words) > 0 && strings.Trim(words[0], "*`.,:;!") == "RED"
}

func containsAnswerLine(text, answer string) bool {
	for _, line := range strings.Split(text, "\n") {
		if strings.Trim(strings.TrimSpace(line), "*`.,:;!") == answer {
			return true
		}
	}
	return false
}
func invoke(parent context.Context, s driver.Session, message string, timeout time.Duration) (driver.Outcome, []driver.Event, error) {
	return invokeInput(parent, s, driver.Input{Message: message}, timeout)
}

func invokeInput(
	parent context.Context,
	s driver.Session,
	input driver.Input,
	timeout time.Duration,
) (driver.Outcome, []driver.Event, error) {
	ctx, cancel := context.WithTimeout(parent, timeout)
	defer cancel()
	events := make(chan driver.Event, 64)
	type response struct {
		out driver.Outcome
		err error
	}
	done := make(chan response, 1)
	go func() { o, e := s.Run(ctx, input, events); done <- response{o, e} }()
	var seen []driver.Event
	for {
		select {
		case event := <-events:
			seen = append(seen, driver.Event{Kind: event.Kind})
		case r := <-done:
			return r.out, seen, r.err
		case <-ctx.Done():
			select {
			case r := <-done:
				return r.out, seen, r.err
			case <-time.After(10 * time.Second):
				return driver.Outcome{}, seen, context.DeadlineExceeded
			}
		}
	}
}
func errorName(err error) string {
	if err == nil {
		return ""
	}
	if err == context.DeadlineExceeded {
		return "timeout"
	}
	if err == context.Canceled {
		return "cancelled"
	}
	var failure *protocol.Error
	if errors.As(err, &failure) {
		return failure.Name
	}
	return fmt.Sprintf("%T", err)
}

func actual(err error, text, root string) string {
	if err != nil {
		return errorName(err)
	}
	text = strings.ReplaceAll(text, root, "<workdir>")
	if home, e := os.UserHomeDir(); e == nil {
		text = strings.ReplaceAll(text, home, "<home>")
	}
	text = strings.ReplaceAll(text, "dfa_compat_fixture", "[fixture credential]")
	r := []rune(text)
	if len(r) > 200 {
		r = r[:200]
	}
	return string(r)
}
