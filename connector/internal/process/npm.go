// Package process runs runtime processes and their children.
package process

import (
	"encoding/json"
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
)

// ResolveNPMShim starts npm CLI entry points with Node, avoiding cmd.exe prompt interpolation.
func ResolveNPMShim(executable string, args []string) (string, []string, error) {
	name := strings.TrimSuffix(filepath.Base(executable), filepath.Ext(executable))
	modules := filepath.Join(filepath.Dir(executable), "node_modules")
	entries, err := os.ReadDir(modules)
	if err != nil {
		return "", nil, fmt.Errorf("cannot resolve npm shim; configure the native executable instead")
	}
	packages := []string{}
	for _, e := range entries {
		path := filepath.Join(modules, e.Name())
		if strings.HasPrefix(e.Name(), "@") {
			children, err := os.ReadDir(path)
			if err != nil {
				continue
			}
			for _, child := range children {
				packages = append(packages, filepath.Join(path, child.Name()))
			}
		} else {
			packages = append(packages, path)
		}
	}
	for _, dir := range packages {
		data, err := os.ReadFile(filepath.Join(dir, "package.json"))
		if err != nil {
			continue
		}
		var pkg struct {
			Name string
			Bin  json.RawMessage
		}
		if json.Unmarshal(data, &pkg) != nil {
			continue
		}
		var bins map[string]string
		if json.Unmarshal(pkg.Bin, &bins) != nil {
			var bin string
			if json.Unmarshal(pkg.Bin, &bin) != nil {
				continue
			}
			bins = map[string]string{filepath.Base(pkg.Name): bin}
		}
		target := bins[name]
		if target == "" {
			continue
		}
		script := filepath.Join(dir, filepath.FromSlash(target))
		relative, err := filepath.Rel(dir, script)
		if err != nil || relative == ".." || strings.HasPrefix(relative, ".."+string(filepath.Separator)) {
			return "", nil, fmt.Errorf("invalid npm entry point")
		}
		if _, err = os.Stat(script); err != nil {
			return "", nil, err
		}
		node := filepath.Join(filepath.Dir(executable), "node.exe")
		if _, err = os.Stat(node); err != nil {
			node, err = exec.LookPath("node")
			if err != nil {
				return "", nil, fmt.Errorf("the npm runtime requires Node.js")
			}
		}
		return node, append([]string{script}, args...), nil
	}
	return "", nil, fmt.Errorf("npm shim has no matching package entry point")
}
