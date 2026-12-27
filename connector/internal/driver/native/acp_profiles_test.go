package native

import (
	"context"
	"errors"
	"os"
	"strings"
	"testing"

	"github.com/SPX-Riddle/duofolk/connector/internal/catalog"
	"github.com/SPX-Riddle/duofolk/connector/internal/config"
	"github.com/SPX-Riddle/duofolk/connector/internal/driver"
	"github.com/SPX-Riddle/duofolk/connector/internal/protocol"
)

func TestEveryACPRuntimeHasOneProfileWithExplicitModes(t *testing.T) {
	seen := map[string]bool{}
	for _, p := range acpProfiles {
		r, ok := catalog.Lookup(p.ID)
		if !ok || !r.ACP || seen[p.ID] {
			t.Fatal("profile without a single ACP catalog entry", p.ID)
		}
		seen[p.ID] = true
		// restricted may be left out when the runtime has no way to meet the restricted rules;
		// its restricted sessions then fail as unsupported.
		if _, ok := p.Modes["full"]; !ok {
			t.Fatal(p.ID, "has no full run mode")
		}
		for mode, steps := range p.Modes {
			if mode != "full" && mode != "restricted" {
				t.Fatal(p.ID, "unknown run mode", mode)
			}
			switching := steps.SessionMode != "" || len(steps.ConfigOptions) > 0
			atLaunch := len(steps.ProcessArgs) > 0 || len(steps.ProcessEnv) > 0
			if steps.Keep == switching || !steps.Keep && !switching && !atLaunch {
				t.Fatal(p.ID, mode, "must either keep the default mode or switch it explicitly")
			}
		}
	}
	for _, r := range catalog.All() {
		if r.ACP && !seen[r.ID] {
			t.Fatal("ACP runtime without a profile", r.ID)
		}
	}
}

func unsupported(err error) bool {
	var failure *protocol.Error
	return errors.As(err, &failure) && failure.Name == "UNSUPPORTED_RUNTIME"
}

func TestACPAppliesTheExplicitModeAndFailsWhenItIsMissing(t *testing.T) {
	offered := map[string]any{
		"sessionId": "new-session",
		"configOptions": []any{
			map[string]any{"id": "model", "currentValue": "fixture-model", "options": []any{}},
			map[string]any{"id": "mode", "currentValue": "build", "options": []any{
				map[string]any{"value": "build"}, map[string]any{"value": "plan"},
			}},
			// A boolean option must not break decoding of the others.
			map[string]any{"id": "multitask", "type": "boolean", "currentValue": false},
		},
	}
	for _, mode := range []string{"full", "restricted"} {
		sessions, _ := savedSessions(t)
		r := &acpReplay{session: offered}
		a := &ACP{Options: Options{Agent: config.Agent{Runtime: "opencode"}, Sessions: sessions}, client: r}
		s, err := a.OpenSession(context.Background(), "context", mode)
		if err != nil {
			t.Fatal(err)
		}
		want := map[string]string{"full": "build", "restricted": "plan"}[mode]
		if strings.Join(r.methods, ",") != "session/new,session/set_config_option" ||
			r.params[1].(map[string]string)["value"] != want || s.(*acpSession).model != "fixture-model" {
			t.Fatal(mode, r.methods, r.params, s.(*acpSession).model)
		}
	}
	// A runtime that renamed its mode values fails instead of keeping a permissive default.
	sessions, _ := savedSessions(t)
	r := &acpReplay{session: map[string]any{"sessionId": "new-session", "configOptions": []any{
		map[string]any{"id": "mode", "options": []any{map[string]any{"value": "agent"}}},
	}}}
	a := &ACP{Options: Options{Agent: config.Agent{Runtime: "opencode"}, Sessions: sessions}, client: r}
	if _, err := a.OpenSession(context.Background(), "context", "restricted"); !unsupported(err) {
		t.Fatal("a missing mode value was accepted", err)
	}
}

func TestACPRunModeWithoutAProfileEntryIsUnsupported(t *testing.T) {
	defer func(original []acpProfile) { acpProfiles = original }(acpProfiles)
	acpProfiles = append(acpProfiles, acpProfile{ID: "fixture", Modes: map[string]acpMode{"full": {SessionMode: "yolo"}}})
	sessions, _ := savedSessions(t)
	r := &acpReplay{session: map[string]any{
		"sessionId": "new-session",
		"modes":     map[string]any{"availableModes": []any{map[string]any{"id": "yolo"}, map[string]any{"id": "plan"}}},
	}}
	a := &ACP{Options: Options{Agent: config.Agent{Runtime: "fixture"}, Sessions: sessions}, client: r}
	if _, err := a.OpenSession(context.Background(), "restricted", "restricted"); !unsupported(err) || len(r.methods) != 0 {
		t.Fatal("a run mode missing from the profile must fail before any request", err, r.methods)
	}
	if _, err := a.OpenSession(context.Background(), "full", "full"); err != nil ||
		strings.Join(r.methods, ",") != "session/new,session/set_mode" || r.params[1].(map[string]string)["modeId"] != "yolo" {
		t.Fatal(err, r.methods, r.params)
	}
	acpProfiles[len(acpProfiles)-1].Modes["full"] = acpMode{SessionMode: "bypass"}
	if _, err := a.OpenSession(context.Background(), "other", "full"); err != nil ||
		strings.Join(r.methods[2:], ",") != "session/new" ||
		!strings.Contains(a.RuntimeDetail(), "skipped unsupported mode bypass") {
		t.Fatal("full mode should continue with a detail", err, r.methods, a.RuntimeDetail())
	}
}

func TestGooseRestrictedSessionsAreUnsupported(t *testing.T) {
	sessions, _ := savedSessions(t)
	r := &acpReplay{session: map[string]any{
		"sessionId": "new-session",
		"modes": map[string]any{"availableModes": []any{
			map[string]any{"id": "auto"}, map[string]any{"id": "approve"}, map[string]any{"id": "smart_approve"},
		}},
	}}
	a := &ACP{Options: Options{Agent: config.Agent{Runtime: "goose"}, Sessions: sessions}, client: r}
	if _, err := a.OpenSession(context.Background(), "restricted", "restricted"); !unsupported(err) || len(r.methods) != 0 {
		t.Fatal("goose restricted must fail before any request", err, r.methods)
	}
	if _, err := a.OpenSession(context.Background(), "full", "full"); err != nil ||
		strings.Join(r.methods, ",") != "session/new,session/set_mode" || r.params[1].(map[string]string)["modeId"] != "auto" {
		t.Fatal(err, r.methods, r.params)
	}
}

func TestTextNeedsMessageIDDropsRuntimeNoticesFromTheReply(t *testing.T) {
	defer func(original []acpProfile) { acpProfiles = original }(acpProfiles)
	acpProfiles = append(acpProfiles, acpProfile{ID: "fixture", Modes: map[string]acpMode{"full": {Keep: true}}})
	// The oversized notice must not count towards the output limit when it is dropped.
	notice := strings.Repeat("n", protocol.MaxFileBytes)
	for _, needsID := range []bool{true, false} {
		acpProfiles[len(acpProfiles)-1].TextNeedsMessageID = needsID
		sessions, _ := savedSessions(t)
		r := &acpReplay{chunks: []string{"Info: notice", "O", "K"}, chunkIDs: []string{"", "m1", "m1"}}
		if needsID {
			r.chunks[0] = notice
		}
		a := &ACP{Options: Options{Agent: config.Agent{Runtime: "fixture"}, Sessions: sessions}, client: r}
		s, err := a.OpenSession(context.Background(), "context", "full")
		if err != nil {
			t.Fatal(err)
		}
		events := make(chan driver.Event, 8)
		out, err := s.Run(context.Background(), driver.Input{Message: "task"}, events)
		want := map[bool]string{true: "OK", false: "Info: noticeOK"}[needsID]
		if err != nil || out.Text != want || len(events) != 3 {
			t.Fatal(needsID, out.Text, err, len(events))
		}
		close(events)
		preview, working := "", 0
		for event := range events {
			switch event.Kind {
			case driver.Text:
				preview += event.Text
			case driver.Working:
				working++
			default:
				t.Fatal("a message chunk must stream text or show activity", event.Kind)
			}
		}
		// A dropped notice only shows activity; the reply chunks stream as they arrive.
		if preview != want || working != map[bool]int{true: 1, false: 0}[needsID] {
			t.Fatal(needsID, preview, working)
		}
	}
}

// In full mode a missing setting is skipped and reported, so the turn runs; restricted keeps failing.
func TestACPFullModeSkipsAMissingSettingAndReportsIt(t *testing.T) {
	renamed := map[string]any{"sessionId": "new-session", "configOptions": []any{
		map[string]any{"id": "mode", "options": []any{map[string]any{"value": "agent"}}},
	}}
	sessions, _ := savedSessions(t)
	r := &acpReplay{session: renamed}
	a := &ACP{Options: Options{Agent: config.Agent{Runtime: "opencode"}, Sessions: sessions}, client: r}
	s, err := a.OpenSession(context.Background(), "context", "full")
	if err != nil {
		t.Fatal(err)
	}
	if strings.Join(r.methods, ",") != "session/new" || !strings.Contains(a.RuntimeDetail(), "skipped unsupported setting mode=build") {
		t.Fatal(r.methods, a.RuntimeDetail())
	}
	if _, err = s.Run(context.Background(), driver.Input{Message: "task"}, make(chan driver.Event, 8)); err != nil {
		t.Fatal("the turn must still run", err)
	}
}

// When the OpenClaw Gateway cannot apply its session policy, a full session opens with the
// runtime's defaults and says so; a restricted session fails, because its policy is the boundary.
func TestOpenClawPolicyFailureBlocksOnlyRestrictedSessions(t *testing.T) {
	exe, err := os.Executable()
	if err != nil {
		t.Fatal(err)
	}
	versionRuntime(t, "fail") // every gateway call exits with an error
	for _, mode := range []string{"full", "restricted"} {
		sessions, _ := savedSessions(t)
		r := &acpReplay{}
		a := &ACP{Options: Options{Agent: config.Agent{Runtime: "openclaw", Executable: exe}, Environment: os.Environ(), Sessions: sessions}, client: r}
		_, err := a.OpenSession(context.Background(), "context", mode)
		if mode == "full" && (err != nil || !strings.Contains(a.RuntimeDetail(), "OpenClaw Gateway policy could not be applied")) {
			t.Fatal("full mode must continue and report the failure", err, a.RuntimeDetail())
		}
		if mode == "restricted" && (!unsupported(err) || len(r.methods) != 0) {
			t.Fatal("restricted mode must not open a session without its policy", err, r.methods)
		}
	}
}
