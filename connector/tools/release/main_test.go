package main

import (
	"strings"
	"testing"
)

func TestReleaseVersions(t *testing.T) {
	for _, value := range []string{"0.0.1", "1.0.0-rc.1", "1.2.3-alpha-beta.10"} {
		if !validVersion(value) {
			t.Errorf("valid release rejected: %s", value)
		}
	}
	for _, value := range []string{"", "v1.0.0", "01.0.0", "1.0", "1.0.0-rc.01", "1.0.0-", "../1.0.0", "1.0.0\n"} {
		if validVersion(value) {
			t.Errorf("invalid release accepted: %q", value)
		}
	}
}

func TestReleaseEnvironmentCannotInjectFakeDriver(t *testing.T) {
	result := buildEnvironment(
		[]string{"PATH=/tools", "GOFLAGS=-tags=duofolk_fake", "GOARCH=arm64", "GOWORK=/other/go.work", "GOENV=/other/go.env"},
		"linux",
		"amd64",
	)
	joined := strings.Join(result, "\n")
	for _, forbidden := range []string{"duofolk_fake", "GOARCH=arm64", "/other/go.work", "/other/go.env"} {
		if strings.Contains(joined, forbidden) {
			t.Fatalf("uncontrolled build setting: %s", joined)
		}
	}
	for _, required := range []string{"PATH=/tools", "GOARCH=amd64", "GOOS=linux", "CGO_ENABLED=0", "GOFLAGS=", "GOWORK=off", "GOENV=off"} {
		if !strings.Contains(joined, required) {
			t.Errorf("missing build setting: %s", required)
		}
	}
}
