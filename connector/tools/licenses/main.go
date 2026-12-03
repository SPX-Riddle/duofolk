// Command licenses verifies the small dependency set against permissive-license text.
package main

import (
	"encoding/json"
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
)

func main() {
	command := exec.Command("go", "list", "-m", "-json", "all")
	output, err := command.StdoutPipe()
	must(err)
	command.Stderr = os.Stderr
	must(command.Start())
	decoder := json.NewDecoder(output)
	count := 0
	for {
		var module struct {
			Path, Dir string
			Main      bool
		}
		err = decoder.Decode(&module)
		if err == io.EOF {
			break
		}
		must(err)
		if module.Main {
			continue
		}
		if module.Dir == "" {
			fmt.Fprintln(os.Stderr, "Run go mod download all before checking dependency licenses.")
			os.Exit(1)
		}
		accepted := false
		for _, name := range []string{"LICENSE", "LICENSE.txt", "LICENSE.md", "COPYING"} {
			b, err := os.ReadFile(filepath.Join(module.Dir, name))
			if err != nil {
				continue
			}
			if permissiveLicense(string(b)) {
				accepted = true
				break
			}
		}
		if !accepted {
			fmt.Fprintln(os.Stderr, "Dependency requires license review: "+module.Path)
			os.Exit(1)
		}
		count++
	}
	must(command.Wait())
	fmt.Printf("Permissive license checks passed for %d dependency modules.\n", count)
}

func permissiveLicense(text string) bool {
	text = strings.Join(strings.Fields(text), " ")
	return strings.Contains(text, "Permission is hereby granted, free of charge") ||
		strings.Contains(text, "Apache License") && strings.Contains(text, "Version 2.0") ||
		strings.Contains(text, "Redistribution and use in source and binary forms") ||
		strings.Contains(text, "Permission to use, copy, modify, and distribute this software for any purpose with or without fee is hereby granted") &&
			strings.Contains(text, "THE SOFTWARE IS PROVIDED \"AS IS\" AND THE AUTHOR DISCLAIMS ALL WARRANTIES")
}
func must(err error) {
	if err != nil {
		panic(err)
	}
}
