package native

import (
	"encoding/json"
	"fmt"
	"strings"
)

var (
	opencodeEnvironment = configContentEnvironment("OPENCODE_CONFIG_CONTENT")
	// Kilo Code is derived from OpenCode and reads the same inline configuration under its own name.
	kiloEnvironment = configContentEnvironment("KILO_CONFIG_CONTENT")
)

// configContentEnvironment sets the approval policy in the inline configuration held by variable,
// keeping the other settings the owner put there.
func configContentEnvironment(variable string) func([]string) ([]string, error) {
	return func(base []string) ([]string, error) {
		out := []string{}
		settings := map[string]any{}
		for _, entry := range base {
			key, value, _ := strings.Cut(entry, "=")
			if key == variable {
				if err := json.Unmarshal([]byte(value), &settings); err != nil {
					return nil, fmt.Errorf("%s must be valid JSON for connector overrides", variable)
				}
				continue
			}
			out = append(out, entry)
		}
		// Apply the approval policy explicitly; inheriting an allowlist would bypass ACP permission requests.
		settings["permission"] = map[string]string{
			"*":     "ask",
			"read":  "allow",
			"glob":  "allow",
			"grep":  "allow",
			"list":  "allow",
			"skill": "allow",
		}
		data, err := json.Marshal(settings)
		if err != nil {
			return nil, err
		}
		return append(out, variable+"="+string(data)), nil
	}
}
