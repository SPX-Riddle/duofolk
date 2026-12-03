// Command release builds the six supported targets with an explicit keyring.
package main

import (
	"encoding/base64"
	"encoding/json"
	"flag"
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"strings"
)

func main() {
	version := flag.String("version", "", "release version")
	keyFile := flag.String("keys", "", "production public keyring JSON")
	out := flag.String("out", "bin/release", "output directory")
	development := flag.Bool("development", false, "allow development keys for private test artifacts only")
	flag.Parse()
	if !validVersion(*version) || *keyFile == "" {
		panic("--version (SemVer, including prereleases) and --keys are required")
	}
	b, err := os.ReadFile(*keyFile)
	must(err)
	var keys map[string]string
	must(json.Unmarshal(b, &keys))
	if len(keys) == 0 {
		panic("production keyring is empty")
	}
	for id, value := range keys {
		if (!*development && strings.Contains(strings.ToLower(id), "dev")) || !regexp.MustCompile(`^[A-Za-z0-9_-]+$`).MatchString(id) {
			panic("invalid production key ID")
		}
		key, err := base64.StdEncoding.DecodeString(value)
		must(err)
		if len(key) != 32 {
			panic("invalid public key")
		}
	}
	b, err = json.Marshal(keys)
	must(err)
	prefix := "github.com/SPX-Riddle/duofolk/connector/internal/buildinfo."
	flags := "-X " + prefix + "Version=" + *version + " -X " + prefix + fmt.Sprintf(
		"Development=%t",
		*development,
	) + " -X '" + prefix + "PublicKeys=" + string(
		b,
	) + "'"
	must(os.MkdirAll(*out, 0755))
	for _, platform := range []string{"darwin-amd64", "darwin-arm64", "linux-amd64", "linux-arm64", "windows-amd64", "windows-arm64"} {
		parts := strings.Split(platform, "-")
		name := "duofolk-" + *version + "-" + platform
		if parts[0] == "windows" {
			name += ".exe"
		}
		path := filepath.Join(*out, name)
		cmd := exec.Command("go", "build", "-trimpath", "-ldflags", flags, "-o", path, "./cmd/duofolk")
		cmd.Env = buildEnvironment(os.Environ(), parts[0], parts[1])
		cmd.Stdout = os.Stdout
		cmd.Stderr = os.Stderr
		must(cmd.Run())
		symbols, err := exec.Command("go", "tool", "nm", path).Output()
		must(err)
		if strings.Contains(string(symbols), "/driver/fake.") {
			panic("fake driver symbols in production artifact")
		}
		fmt.Println("Built " + name)
	}
}

func validVersion(version string) bool {
	if !regexp.MustCompile(`^(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)(-[0-9A-Za-z-]+(\.[0-9A-Za-z-]+)*)?$`).MatchString(version) {
		return false
	}
	_, pre, _ := strings.Cut(version, "-")
	for _, identifier := range strings.Split(pre, ".") {
		if len(identifier) > 1 && identifier[0] == '0' && strings.Trim(identifier, "0123456789") == "" {
			return false
		}
	}
	return true
}

func buildEnvironment(environment []string, system, arch string) []string {
	var result []string
	for _, value := range environment {
		name, _, _ := strings.Cut(value, "=")
		switch name {
		case "GOOS", "GOARCH", "CGO_ENABLED", "GOFLAGS", "GOWORK", "GOENV":
			continue
		}
		result = append(result, value)
	}
	// A developer's GOFLAGS must never add the fake driver or replace release linker flags.
	return append(result, "GOOS="+system, "GOARCH="+arch, "CGO_ENABLED=0", "GOFLAGS=", "GOWORK=off", "GOENV=off")
}

func must(err error) {
	if err != nil {
		panic(err)
	}
}
