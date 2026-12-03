package native

import "testing"

func TestParseOpenClawModel(t *testing.T) {
	cases := []struct {
		name string
		raw  string
		want string
	}{
		{
			name: "resolved provider and model with warning prefix",
			raw:  "openclaw: Retrying with node\n{\"ok\":true,\"resolved\":{\"modelProvider\":\"deepseek\",\"model\":\"deepseek-flash\"}}",
			want: "deepseek/deepseek-flash",
		},
		{
			name: "falls back to entry when resolved is absent",
			raw:  `{"ok":true,"entry":{"modelProvider":"anthropic","model":"claude-sonnet"}}`,
			want: "anthropic/claude-sonnet",
		},
		{
			name: "does not duplicate provider when model already contains slash",
			raw:  `{"ok":true,"resolved":{"modelProvider":"deepseek","model":"deepseek/deepseek-flash"}}`,
			want: "deepseek/deepseek-flash",
		},
		{
			name: "returns bare model when provider is empty",
			raw:  `{"ok":true,"resolved":{"model":"custom-model"}}`,
			want: "custom-model",
		},
		{
			name: "ignores malformed or empty output",
			raw:  "not json",
			want: "",
		},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			if got := parseOpenClawModel([]byte(tc.raw)); got != tc.want {
				t.Fatalf("parseOpenClawModel() = %q, want %q", got, tc.want)
			}
		})
	}
}
