//go:build duofolk_fake

package main

import (
	"context"
	"testing"
)

func TestStoppingLoadDoesNotCountAsServerFailure(t *testing.T) {
	m := &metrics{}
	m.failedRequest(context.Background())
	ctx, stop := context.WithCancel(context.Background())
	stop()
	m.failedRequest(ctx)
	if m.failures.Load() != 1 || m.interrupted.Load() != 1 {
		t.Fatal("test deadline was counted as a server error")
	}
}
