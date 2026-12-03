// Command devkey creates a local development-only signing keypair.
package main

import (
	"crypto/ed25519"
	"crypto/rand"
	"encoding/base64"
	"encoding/json"
	"flag"
	"fmt"
	"os"
	"path/filepath"

	"github.com/SPX-Riddle/duofolk/connector/internal/store"
)

func main() {
	directory := flag.String("out", ".devkey", "private development key directory")
	flag.Parse()
	if _, err := os.Stat(filepath.Join(*directory, "private.key")); err == nil {
		panic("development key already exists")
	}
	public, private, err := ed25519.GenerateKey(rand.Reader)
	if err != nil {
		panic(err)
	}
	encoded := base64.StdEncoding.EncodeToString(private)
	if err = store.AtomicWrite(filepath.Join(*directory, "private.key"), []byte(encoded), 0600); err != nil {
		panic(err)
	}
	keys, _ := json.Marshal(map[string]string{"development": base64.StdEncoding.EncodeToString(public)})
	if err = store.AtomicWrite(filepath.Join(*directory, "public.json"), keys, 0600); err != nil {
		panic(err)
	}
	fmt.Println("Development keypair created. Never use this key in release builds.")
}
