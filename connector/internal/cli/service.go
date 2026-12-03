package cli

import (
	"context"
	"os/signal"
	"syscall"

	"github.com/SPX-Riddle/duofolk/connector/internal/config"
	"github.com/SPX-Riddle/duofolk/connector/internal/control"
	"github.com/SPX-Riddle/duofolk/connector/internal/daemon"
	"github.com/SPX-Riddle/duofolk/connector/internal/service"
	"github.com/spf13/cobra"
)

func serviceCommand() *cobra.Command {
	group := &cobra.Command{Use: "service", Short: "manage the connector service"}
	group.AddCommand(
		&cobra.Command{
			Use:   "run",
			Args:  cobra.NoArgs,
			Short: "run the connector in the foreground",
			RunE: func(cmd *cobra.Command, args []string) error {
				ctx, stop := signal.NotifyContext(cmd.Context(), syscall.SIGINT, syscall.SIGTERM)
				defer stop()
				home, err := config.Home()
				if err != nil {
					return err
				}
				if err = service.RestoreEnvironment(home); err != nil {
					return err
				}
				d := &daemon.Daemon{
					Home:        home,
					StageUpdate: func(ctx context.Context) (bool, error) { return stageAutomaticUpdate(ctx, home) },
					Action:      func(ctx context.Context, r control.Request) error { return perform(ctx, home, r) },
				}
				return d.Run(ctx)
			},
		},
	)
	for _, action := range []string{"install", "uninstall", "start", "stop", "restart"} {
		group.AddCommand(
			&cobra.Command{
				Use:   action,
				Args:  cobra.NoArgs,
				Short: action + " the system service",
				RunE: func(cmd *cobra.Command, args []string) error {
					home, err := config.Home()
					if err != nil {
						return err
					}
					if action == "stop" || action == "restart" {
						if scheduled, err := schedule(cmd.Context(), home, control.Request{Action: "service-" + action}); err != nil ||
							scheduled {
							return err
						}
					}
					manager, err := service.New(home)
					if err != nil {
						return err
					}
					actions := map[string]func(context.Context) error{
						"install":   manager.Install,
						"uninstall": manager.Uninstall,
						"start":     manager.Start,
						"stop":      manager.Stop,
						"restart":   manager.Restart,
					}
					if err = actions[action](cmd.Context()); err != nil {
						return err
					}
					printResult("service " + action + " completed")
					return nil
				},
			},
		)
	}
	return group
}
