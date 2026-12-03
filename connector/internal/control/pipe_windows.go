//go:build windows

package control

import (
	"context"
	"crypto/sha256"
	"fmt"
	"net"

	"github.com/Microsoft/go-winio"
	"golang.org/x/sys/windows"
)

func pipeName(home string) string {
	return fmt.Sprintf(`\\.\pipe\duofolk-%x`, sha256.Sum256([]byte(home)))
}
func listen(home string) (net.Listener, error) {
	token := windows.GetCurrentProcessToken()
	user, err := token.GetTokenUser()
	if err != nil {
		return nil, err
	}
	return winio.ListenPipe(
		pipeName(home),
		&winio.PipeConfig{
			SecurityDescriptor: "D:P(A;;GA;;;" + user.User.Sid.String() + ")",
			InputBufferSize:    65536,
			OutputBufferSize:   65536,
		},
	)
}
func dial(ctx context.Context, home string) (net.Conn, error) {
	return winio.DialPipeContext(ctx, pipeName(home))
}
