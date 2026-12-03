package cli

import (
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"runtime"

	"github.com/SPX-Riddle/duofolk/connector/internal/buildinfo"
	"github.com/SPX-Riddle/duofolk/connector/internal/protocol"
	"github.com/spf13/cobra"
)

var jsonOutput bool
var homeFlag string

var root = &cobra.Command{
	Use:           "duofolk",
	Short:         "duofolk local connector",
	SilenceUsage:  true,
	SilenceErrors: true,
	PersistentPreRunE: func(cmd *cobra.Command, args []string) error {
		if homeFlag != "" {
			return os.Setenv("DUOFOLK_HOME", homeFlag)
		}
		return nil
	},
}

func init() {
	root.PersistentFlags().BoolVar(&jsonOutput, "json", false, "write machine-readable output")
	root.PersistentFlags().StringVar(&homeFlag, "home", "", "override connector data directory")
	root.AddCommand(
		versionCommand(),
		statusCommand(),
		verifyInstallCommand(),
		serviceCommand(),
		connectCommand(),
		agentCommand(),
		doctorCommand(),
		logsCommand(),
		updateCommand(),
		uninstallCommand(),
		maintenanceCommand(),
	)
}

// Execute runs the command line and exits with a non-zero status on failure.
func Execute() {
	if err := root.Execute(); err != nil {
		var failure *protocol.Error
		if !errors.As(err, &failure) {
			failure = protocol.Fail("INVALID_ARGUMENT", err.Error())
		}
		fmt.Fprintln(os.Stderr, failure)
		os.Exit(1)
	}
}
func printResult(value any) {
	if jsonOutput {
		_ = json.NewEncoder(os.Stdout).Encode(value)
		return
	}
	if message, ok := value.(string); ok {
		fmt.Println(message)
		return
	}
	b, err := json.MarshalIndent(value, "", "  ")
	if err == nil {
		fmt.Println(string(b))
	}
}
func versionCommand() *cobra.Command {
	return &cobra.Command{
		Use:   "version",
		Short: "show connector version",
		Args:  cobra.NoArgs,
		Run: func(cmd *cobra.Command, args []string) {
			printResult(
				map[string]any{"version": buildinfo.Version, "go": runtime.Version(), "development": buildinfo.Development == "true"},
			)
		},
	}
}
