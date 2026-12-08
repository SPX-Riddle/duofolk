package control

import (
	"context"
	"os"
	"testing"
	"time"
)

func TestPrivateLocalRoundTripAndExclusiveListener(t *testing.T) {
	home, err := os.MkdirTemp("", "df-control-*")
	if err != nil {
		t.Fatal(err)
	}
	defer os.RemoveAll(home)
	l, err := Listen(home)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = l.Close() }()
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	done := make(chan error, 1)
	go func() {
		done <- ServeListener(ctx, l, func(_ context.Context, r Request) (any, error) { return map[string]string{"action": r.Action}, nil })
	}()
	var result map[string]string
	if err = Call(context.Background(), home, Request{Action: "status"}, &result); err != nil || result["action"] != "status" {
		t.Fatal(result, err)
	}
	second, err := Listen(home)
	if err == nil {
		_ = second.Close()
		t.Fatal("second listener accepted")
	}
	cancel()
	select {
	case _ = <-done:
	case <-time.After(3 * time.Second):
		t.Fatal("server did not stop")
	}
}
