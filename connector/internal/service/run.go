package service

import (
	"context"

	"github.com/SPX-Riddle/duofolk/connector/internal/config"
	"github.com/SPX-Riddle/duofolk/connector/internal/daemon"
)

// Run starts the connector service in the foreground and returns when ctx ends.
func Run(ctx context.Context) error {
	home, err := config.Home()
	if err != nil {
		return err
	}
	return (&daemon.Daemon{Home: home}).Run(ctx)
}
