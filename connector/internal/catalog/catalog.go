// Package catalog lists the runtimes the connector supports and the facts about each installed
// product: its command names, tested version and skill directory. config, skill and the drivers
// all read it, so it imports no other connector package. How an ACP runtime is driven is in the
// profile table of driver/native.
package catalog

import "errors"

// Runtime describes one supported runtime.
type Runtime struct {
	// ID is the runtime identifier on the platform.
	ID string
	// Name is the product name used in help text.
	Name string
	// Executables are the command names looked up in PATH, in order.
	Executables []string
	// VersionArgs print the version; empty means --version.
	VersionArgs []string
	// Minimum is the oldest version that passed tools/compat.
	Minimum string
	// SkillRoot is where the runtime loads user-level skills from.
	SkillRoot Dir
	// ACP marks a runtime driven by the generic ACP driver.
	ACP bool
}

// Dir is a directory the runtime lets an environment variable move: the value of Variable when it
// is an absolute path, otherwise Default under the home directory, followed by Sub.
type Dir struct {
	Variable string
	Default  []string
	Sub      []string
}

var runtimes = []Runtime{
	{
		ID: "codex", Name: "Codex", Executables: []string{"codex"}, Minimum: "0.158.0",
		SkillRoot: Dir{Variable: "CODEX_HOME", Default: []string{".codex"}, Sub: []string{"skills"}},
	},
	{
		ID: "claude", Name: "Claude Code", Executables: []string{"claude"}, Minimum: "2.1.272",
		SkillRoot: Dir{Variable: "CLAUDE_CONFIG_DIR", Default: []string{".claude"}, Sub: []string{"skills"}},
	},
	{
		ID: "pi", Name: "pi", Executables: []string{"pi"}, Minimum: "0.87.1",
		SkillRoot: Dir{Variable: "PI_CODING_AGENT_DIR", Default: []string{".pi", "agent"}, Sub: []string{"skills"}},
	},
	{
		ID: "opencode", Name: "OpenCode", Executables: []string{"opencode"}, Minimum: "1.18.33", ACP: true,
		SkillRoot: Dir{Variable: "XDG_CONFIG_HOME", Default: []string{".config"}, Sub: []string{"opencode", "skills"}},
	},
	{
		ID: "openclaw", Name: "OpenClaw", Executables: []string{"openclaw"}, Minimum: "2026.9.3", ACP: true,
		SkillRoot: Dir{Variable: "OPENCLAW_STATE_DIR", Default: []string{".openclaw"}, Sub: []string{"skills"}},
	},
	{
		ID: "dsh", Name: "DSH", Executables: []string{"dsh"}, Minimum: "0.2.1-rc.2", ACP: true,
		SkillRoot: Dir{Variable: "DSH_HOME", Default: []string{".dsh"}, Sub: []string{"skills"}},
	},
	{
		ID: "codebuddy", Name: "CodeBuddy Code", Executables: []string{"codebuddy"}, Minimum: "2.186.0", ACP: true,
		SkillRoot: Dir{Variable: "CODEBUDDY_CONFIG_DIR", Default: []string{".codebuddy"}, Sub: []string{"skills"}},
	},
	{
		ID: "qwen", Name: "Qwen Code", Executables: []string{"qwen"}, Minimum: "0.28.6", ACP: true,
		SkillRoot: Dir{Variable: "QWEN_HOME", Default: []string{".qwen"}, Sub: []string{"skills"}},
	},
	{
		ID: "copilot", Name: "GitHub Copilot CLI", Executables: []string{"copilot"}, Minimum: "1.0.116", ACP: true,
		SkillRoot: Dir{Variable: "COPILOT_HOME", Default: []string{".copilot"}, Sub: []string{"skills"}},
	},
	{
		ID: "kimi", Name: "Kimi Code", Executables: []string{"kimi"}, Minimum: "2.8.0", ACP: true,
		SkillRoot: Dir{Variable: "KIMI_CODE_HOME", Default: []string{".kimi-code"}, Sub: []string{"skills"}},
	},
	{
		// ~/.kilo/skills is Kilo's documented global skill directory and outranks the other
		// user-level ones it also reads (~/.kilocode, ~/.config/kilo, ~/.agents, ~/.claude).
		ID: "kilo", Name: "Kilo Code CLI", Executables: []string{"kilo"}, Minimum: "7.8.32", ACP: true,
		SkillRoot: Dir{Default: []string{".kilo"}, Sub: []string{"skills"}},
	},
	{
		ID: "goose", Name: "Goose", Executables: []string{"goose"}, Minimum: "1.61.1", ACP: true,
		SkillRoot: Dir{Variable: "XDG_CONFIG_HOME", Default: []string{".config"}, Sub: []string{"goose", "skills"}},
	},
	{
		ID: "vibe", Name: "Mistral Vibe", Executables: []string{"vibe-acp"}, Minimum: "3.1.5", ACP: true,
		SkillRoot: Dir{Variable: "VIBE_HOME", Default: []string{".vibe"}, Sub: []string{"skills"}},
	},
	{
		ID: "hermes", Name: "Hermes Agent", Executables: []string{"hermes-acp"}, Minimum: "0.19.0", ACP: true,
		SkillRoot: Dir{Variable: "HERMES_HOME", Default: []string{".hermes"}, Sub: []string{"skills"}},
	},
	{
		// cursor-agent is looked up first because agent is a generic command name. Cursor finds user
		// skills under the home directory only; CURSOR_CONFIG_DIR moves its CLI config, not the skills.
		// The version carries a build hash, so the minimum keeps it to compare equal.
		ID: "cursor", Name: "Cursor CLI", Executables: []string{"cursor-agent", "agent"}, Minimum: "2026.11.22-e9042b2", ACP: true,
		SkillRoot: Dir{Default: []string{".cursor"}, Sub: []string{"skills"}},
	},
}

// All returns every supported runtime in help-text order.
func All() []Runtime { return append([]Runtime{}, runtimes...) }

// Lookup returns the runtime with the given ID.
func Lookup(id string) (Runtime, bool) {
	for _, r := range runtimes {
		if r.ID == id {
			return r, true
		}
	}
	return Runtime{}, false
}

// Find returns the first of the runtime's command names that look resolves.
func (r Runtime) Find(look func(name string) (string, error)) (string, error) {
	err := errNoExecutables
	for _, name := range r.Executables {
		var path string
		if path, err = look(name); err == nil {
			return path, nil
		}
	}
	return "", err
}

var errNoExecutables = errors.New("runtime has no command names")
