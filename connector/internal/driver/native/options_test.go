package native

import "testing"

func TestVersionOrdering(t *testing.T) {
	for _, pair := range [][2]string{{"0.1.0-dev", "0.1.0"}, {"0.2.1-rc.2", "0.2.1-rc.10"}, {"1.2.0", "1.10.0"}, {"1.0.0-alpha", "1.0.0-beta"}, {"", "0.1.0"}} {
		if Compare(pair[0], pair[1]) >= 0 || Compare(pair[1], pair[0]) <= 0 {
			t.Fatal(pair)
		}
	}
	if Compare("1.2.3+build", "1.2.3") != 0 {
		t.Fatal("build metadata affected precedence")
	}
}
