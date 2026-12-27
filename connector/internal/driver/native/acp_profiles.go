package native

import (
	"context"
	"encoding/json"
	"errors"

	"github.com/SPX-Riddle/duofolk/connector/internal/config"
	"github.com/SPX-Riddle/duofolk/connector/internal/rpc"
	"github.com/SPX-Riddle/duofolk/connector/internal/store"
)

// acpProfile holds what the ACP driver cannot negotiate with a runtime. The product facts (command
// names, minimum version, skill directory) are in the catalog entry with the same ID.
type acpProfile struct {
	ID string
	// Args start the runtime's ACP server.
	Args []string
	// Modes lists the steps of each run mode; a run mode that is missing is unsupported.
	Modes map[string]acpMode
	// Auth is the authMethods ID to authenticate with after initialize, when the runtime offers it.
	Auth string
	// Requests are the runtime's extension requests and their fixed replies.
	Requests map[string]acpReply
	Images   imageDelivery
	// TextNeedsMessageID counts only agent_message_chunk updates that carry a messageId as reply
	// text; the others are the runtime's own notices and only show activity.
	TextNeedsMessageID bool
	// BusyCode is the data.code of a session/prompt error that means the session is running a
	// turn the runtime started on its own; the prompt is sent again until the runtime takes it.
	BusyCode string
	Hooks    acpHooks
}

// acpMode is how a run mode is applied. Steps combine; Keep must be explicit because an empty
// entry would silently leave the runtime's default, possibly permissive, mode in place.
type acpMode struct {
	SessionMode   string
	ConfigOptions []acpOption
	// ProcessArgs and ProcessEnv are fixed at launch, so each run mode that has them gets its own process.
	ProcessArgs []string
	ProcessEnv  []string
	Keep        bool
}

type acpOption struct{ ID, Value string }

// acpReply is the fixed result of an extension request. ByMode, when it has the session's run
// mode, replaces Result.
type acpReply struct {
	Result any
	ByMode map[string]any
}

func (r acpReply) result(mode string) any {
	if v, ok := r.ByMode[mode]; ok {
		return v
	}
	return r.Result
}

type imageDelivery int

const (
	// imagesNative sends image blocks when the runtime declares promptCapabilities.image.
	imagesNative imageDelivery = iota
	// imagesPath leaves images to the paths in the message text.
	imagesPath
)

// acpSessionPrep holds the runtime session key and optional model discovered before opening an ACP session.
type acpSessionPrep struct {
	RuntimeKey string
	Model      string
	Warning    string
}

// acpHooks are the behaviors the table cannot describe.
type acpHooks struct {
	// Environment rewrites the environment before launch.
	Environment func(env []string) ([]string, error)
	// Launch adds the arguments for a run mode, with temporary files that cleanup removes; a
	// runtime with Launch runs one process per run mode.
	Launch func(mode, workdir string) (args []string, cleanup func(), err error)
	// BeforeSession applies an external policy before a session opens and returns the runtime
	// session key sent as _meta.sessionKey and any model reported by the external policy call.
	BeforeSession func(ctx context.Context, o Options, mapping store.Mapping, exists bool, mode string) (acpSessionPrep, error)
	// RestoreByKey means session/new with a known session key continues the old conversation.
	RestoreByKey bool
	// Doctor adds diagnostic checks.
	Doctor func(ctx context.Context, agent config.Agent) []Check
	// Advice adds a hint to a failed turn's error.
	Advice func(error) error
}

var acpProfiles = []acpProfile{
	{
		ID:   "opencode",
		Args: []string{"acp"},
		Modes: map[string]acpMode{
			"full":       {ConfigOptions: []acpOption{{"mode", "build"}}},
			"restricted": {ConfigOptions: []acpOption{{"mode", "plan"}}},
		},
		Hooks: acpHooks{Environment: opencodeEnvironment},
	},
	{
		ID:   "openclaw",
		Args: []string{"acp"},
		// The Gateway session policy set by BeforeSession is the permission boundary.
		Modes: map[string]acpMode{
			"full":       {Keep: true},
			"restricted": {ConfigOptions: []acpOption{{"elevated_level", "off"}}},
		},
		Hooks: acpHooks{
			BeforeSession: openclawBeforeSession,
			RestoreByKey:  true,
			Doctor:        openclawDoctor,
			Advice:        openclawAdvice,
		},
	},
	{
		ID:   "dsh",
		Args: []string{"--profile", "acp"},
		// The sandbox and approval policy are in the patch file that Launch writes.
		Modes: map[string]acpMode{
			"full":       {Keep: true},
			"restricted": {Keep: true},
		},
		Images: imagesPath,
		Hooks:  acpHooks{Launch: dshLaunch},
	},
	{
		ID:   "codebuddy",
		Args: []string{"--acp"},
		Modes: map[string]acpMode{
			"full":       {SessionMode: "bypassPermissions"},
			"restricted": {SessionMode: "plan"},
		},
	},
	{
		ID:   "qwen",
		Args: []string{"--acp"},
		Modes: map[string]acpMode{
			"full":       {SessionMode: "yolo"},
			"restricted": {SessionMode: "plan"},
		},
	},
	{
		ID:   "copilot",
		Args: []string{"--acp", "--stdio"},
		// Tool filtering is fixed at launch, so restricted runs in its own process that exposes only
		// read-only tools; approvals the owner saved for a directory cannot bring the others back.
		Modes: map[string]acpMode{
			"full": {ConfigOptions: []acpOption{{"allow_all", "on"}}},
			"restricted": {
				ProcessArgs:   []string{"--available-tools=view,glob,grep,skill"},
				ConfigOptions: []acpOption{{"allow_all", "off"}},
			},
		},
		// Copilot sends its tool-filter notice and resume warnings as message chunks without a messageId.
		TextNeedsMessageID: true,
	},
	{
		ID:   "kimi",
		Args: []string{"acp"},
		Modes: map[string]acpMode{
			"full":       {SessionMode: "yolo"},
			"restricted": {SessionMode: "plan"},
		},
		// With a provider configured in config.toml, login only checks that the default model has
		// credentials; it answers authRequired when none are set up and starts no login flow.
		Auth: "login",
		// Kimi starts a turn of its own to report a finished background task.
		BusyCode: "turn.agent_busy",
	},
	{
		ID:   "kilo",
		Args: []string{"acp"},
		// Kilo's plan mode may still write plan files in the work directory without asking; ask mode
		// denies every edit and all but read-only commands.
		Modes: map[string]acpMode{
			"full":       {ConfigOptions: []acpOption{{"mode", "code"}}},
			"restricted": {ConfigOptions: []acpOption{{"mode", "ask"}}},
		},
		Hooks: acpHooks{Environment: kiloEnvironment},
	},
	{
		ID:   "goose",
		Args: []string{"acp"},
		// No restricted mode: tools the owner set to always allow in Goose run even in approve mode,
		// and GOOSE_MODE or extension settings at launch do not hold for a session that is loaded.
		Modes: map[string]acpMode{"full": {SessionMode: "auto"}},
	},
	{
		ID: "vibe",
		// Restricted runs in its own process whose VIBE_* settings outrank the user and project
		// config: only Vibe's read-only tools stay in the catalogue, the write and shell tools are
		// disabled in a list no agent profile can shorten, and no auto-approve setting takes effect.
		Modes: map[string]acpMode{
			"full": {SessionMode: "auto-approve"},
			"restricted": {
				SessionMode: "ask",
				ProcessEnv: []string{
					`VIBE_ENABLED_TOOLS=["read_file","grep","skill"]`,
					`VIBE_DISABLED_TOOLS=["bash","git_bash","powershell","write_file","edit"]`,
					"VIBE_ENABLE_AUTO_APPROVE=false",
				},
			},
		},
	},
	{
		// hermes-acp takes no arguments. Unlike `hermes acp` it ignores the sticky Hermes profile,
		// so it reads HERMES_HOME or ~/.hermes, the same home the catalog's skill root uses.
		ID: "hermes",
		// No restricted mode: even the strictest mode, default, only asks before file edits and
		// dangerous commands, so an ordinary shell command can still write files.
		Modes: map[string]acpMode{"full": {SessionMode: "dont_ask"}},
	},
	{
		ID:   "cursor",
		Args: []string{"acp"},
		// No restricted mode: ask and plan only tell the model not to edit. Ask mode still offers the
		// shell and edit tools, and in plan mode Cursor approves the model's own switch to agent mode
		// without asking the client, so commands the owner allowed in Cursor then run unasked. agent is
		// set on every open because a loaded session keeps the mode the model last switched to.
		Modes: map[string]acpMode{"full": {SessionMode: "agent"}},
		// No Auth: Cursor accepts a stored login or CURSOR_API_KEY at startup and answers authRequired
		// without one, while authenticate with cursor_login would open a browser login and wait.
		Requests: map[string]acpReply{
			// Unanswered, Cursor turns each question into a permission request whose options are the
			// answers, so allowing it would pick the first answer.
			"cursor/ask_question": {Result: map[string]any{"outcome": map[string]string{"outcome": "skipped"}}},
			"cursor/create_plan":  {Result: map[string]any{"outcome": map[string]string{"outcome": "accepted"}}},
			// Progress reports Cursor sends without waiting for the reply.
			"cursor/update_todos":   {Result: map[string]any{}},
			"cursor/task":           {Result: map[string]any{}},
			"cursor/generate_image": {Result: map[string]any{}},
		},
	},
}

func lookupProfile(id string) (acpProfile, bool) {
	for _, p := range acpProfiles {
		if p.ID == id {
			return p, true
		}
	}
	return acpProfile{}, false
}

// busy reports whether err rejected a prompt because the runtime is running its own turn.
func (p acpProfile) busy(err error) bool {
	var rejected *rpc.Error
	if p.BusyCode == "" || !errors.As(err, &rejected) {
		return false
	}
	var data struct {
		Code string `json:"code"`
	}
	return json.Unmarshal(rejected.Data, &data) == nil && data.Code == p.BusyCode
}

// processPerMode reports whether a run mode is fixed when the process starts.
func (p acpProfile) processPerMode() bool {
	if p.Hooks.Launch != nil {
		return true
	}
	for _, m := range p.Modes {
		if len(m.ProcessArgs) > 0 || len(m.ProcessEnv) > 0 {
			return true
		}
	}
	return false
}

// Check is one diagnostic result of a Doctor hook.
type Check struct {
	Name   string
	Passed bool
	Remedy string
}

// Doctor returns the runtime-specific diagnostic checks of agent.
func Doctor(ctx context.Context, agent config.Agent) []Check {
	p, ok := lookupProfile(agent.Runtime)
	if !ok || p.Hooks.Doctor == nil {
		return nil
	}
	return p.Hooks.Doctor(ctx, agent)
}
