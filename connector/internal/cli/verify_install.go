package cli

import (
	"fmt"
	"os"
	"runtime"

	"github.com/SPX-Riddle/duofolk/connector/internal/config"
	"github.com/SPX-Riddle/duofolk/connector/internal/update"
	"github.com/spf13/cobra"
)

func verifyInstallCommand() *cobra.Command {
	return &cobra.Command{
		Use:   "verify-install",
		Short: "verify the installation against a signed manifest",
		Args:  cobra.NoArgs,
		RunE: func(cmd *cobra.Command, args []string) error {
			home, err := config.Home()
			if err != nil {
				return err
			}
			c, err := config.Load(home)
			if err != nil {
				return err
			}
			keys, err := update.TrustedKeys()
			if err != nil {
				return err
			}
			manifest, err := (update.Client{BaseURL: c.BaseURL, Keys: keys}).Manifest(cmd.Context())
			if err != nil {
				return err
			}
			artifact, ok := manifest.Connector[runtime.GOOS+"-"+runtime.GOARCH]
			if !ok {
				return fmt.Errorf("no signed artifact for this platform")
			}
			exe, err := os.Executable()
			if err != nil {
				return err
			}
			if err = update.VerifyFile(exe, artifact); err != nil {
				return err
			}
			printResult(map[string]any{"valid": true, "version": manifest.Version})
			return nil
		},
	}
}
