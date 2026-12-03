package config

import (
	"fmt"
	"os"
	"path/filepath"
	"runtime"
	"strings"
)

// RuntimePath appends dir to pathEnv unless it is already present, so the existing order still decides.
func RuntimePath(pathEnv, dir string) string {
	if dir == "" {
		return pathEnv
	}
	for _, entry := range filepath.SplitList(pathEnv) {
		if samePath(entry, dir) {
			return pathEnv
		}
	}
	if pathEnv == "" {
		return dir
	}
	return pathEnv + string(os.PathListSeparator) + dir
}

// LookPath resolves name against an explicit PATH value; exec.LookPath only reads this process's PATH.
func LookPath(pathEnv, name string) (string, error) {
	names := []string{name}
	if runtime.GOOS == "windows" && filepath.Ext(name) == "" {
		extensions := os.Getenv("PATHEXT")
		if extensions == "" {
			extensions = ".COM;.EXE;.BAT;.CMD"
		}
		names = names[:0]
		for _, extension := range strings.Split(extensions, ";") {
			if extension = strings.TrimSpace(extension); extension != "" {
				names = append(names, name+strings.ToLower(extension))
			}
		}
	}
	for _, dir := range filepath.SplitList(pathEnv) {
		dir = strings.Trim(strings.TrimSpace(dir), `"`)
		if dir == "" || !filepath.IsAbs(dir) {
			continue
		}
		for _, candidate := range names {
			path := filepath.Join(dir, candidate)
			info, err := os.Stat(path)
			if err != nil || info.IsDir() || runtime.GOOS != "windows" && info.Mode().Perm()&0111 == 0 {
				continue
			}
			return path, nil
		}
	}
	return "", fmt.Errorf("%s was not found in PATH or its recorded directory", name)
}

func samePath(a, b string) bool {
	a, b = filepath.Clean(a), filepath.Clean(b)
	if runtime.GOOS == "windows" {
		return strings.EqualFold(a, b)
	}
	return a == b
}
