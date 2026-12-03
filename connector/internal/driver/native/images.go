package native

import (
	"fmt"
	"io"
	"net/http"
	"os"
	"strings"

	"github.com/SPX-Riddle/duofolk/connector/internal/protocol"
)

func imageData(path string) ([]byte, string, error) {
	file, err := os.Open(path)
	if err != nil {
		return nil, "", err
	}
	defer file.Close()
	data, err := io.ReadAll(io.LimitReader(file, protocol.MaxFileBytes+1))
	if err != nil || len(data) > protocol.MaxFileBytes {
		return nil, "", fmt.Errorf("image exceeds attachment limit")
	}
	mime := http.DetectContentType(data)
	if !strings.HasPrefix(mime, "image/") {
		return nil, "", fmt.Errorf("invalid image content")
	}
	return data, mime, nil
}
