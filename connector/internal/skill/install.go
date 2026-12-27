// Package skill installs the platform skill into a runtime.
package skill

import (
	"archive/tar"
	"compress/gzip"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"strings"
)

// Install stages an entirely new tree; archive links and traversal are never extracted.
func Install(archive, destination string) error { return InstallRelease(archive, destination, "") }

// InstallRelease installs like Install and records in the new tree when its release was published
// (UTC, in the protocol time format). The record is part of the staged tree, so the installed files
// and their release are replaced together; see Installed.
func InstallRelease(archive, destination, publishedAt string) error {
	input, err := os.Open(archive)
	if err != nil {
		return err
	}
	defer input.Close()
	gz, err := gzip.NewReader(input)
	if err != nil {
		return err
	}
	defer func() { _ = gz.Close() }()
	parent := filepath.Dir(destination)
	if err = os.MkdirAll(parent, 0700); err != nil {
		return err
	}
	stage, err := os.MkdirTemp(parent, ".skill-*")
	if err != nil {
		return err
	}
	defer os.RemoveAll(stage)
	reader := tar.NewReader(gz)
	var total int64
	count := 0
	for {
		header, err := reader.Next()
		if err == io.EOF {
			break
		}
		if err != nil {
			return err
		}
		count++
		total += header.Size
		if count > 2000 || total > 20<<20 || header.Size < 0 {
			return fmt.Errorf("skill archive exceeds limits")
		}
		name := strings.TrimPrefix(header.Name, "./")
		if name == "" {
			continue
		}
		clean := filepath.Clean(name)
		if filepath.IsAbs(name) || clean == ".." || strings.HasPrefix(clean, ".."+string(filepath.Separator)) ||
			strings.Contains(name, "\\") ||
			strings.Contains(name, ":") {
			return fmt.Errorf("unsafe skill archive path")
		}
		target := filepath.Join(stage, clean)
		switch header.Typeflag {
		case tar.TypeDir:
			if err = os.MkdirAll(target, 0700); err != nil {
				return err
			}
		case tar.TypeReg:
			if err = os.MkdirAll(filepath.Dir(target), 0700); err != nil {
				return err
			}
			file, err := os.OpenFile(target, os.O_CREATE|os.O_EXCL|os.O_WRONLY, 0600)
			if err != nil {
				return err
			}
			_, copyErr := io.CopyN(file, reader, header.Size)
			closeErr := file.Close()
			if copyErr != nil {
				return copyErr
			}
			if closeErr != nil {
				return closeErr
			}
		default:
			return fmt.Errorf("skill archive links and special files are not supported")
		}
	}
	if _, err = os.Stat(filepath.Join(stage, "SKILL.md")); err != nil {
		nested := filepath.Join(stage, "duofolk")
		if _, nestedErr := os.Stat(filepath.Join(nested, "SKILL.md")); nestedErr != nil {
			return fmt.Errorf("skill archive has no SKILL.md")
		}
		stage = nested
	}
	if err = writeRelease(stage, publishedAt); err != nil {
		return err
	}
	previous := destination + ".previous"
	// A leftover from an earlier run; a failed removal makes the Rename below fail.
	_ = os.RemoveAll(previous)
	replaced := false
	if _, err = os.Stat(destination); err == nil {
		if err = os.Rename(destination, previous); err != nil {
			return err
		}
		replaced = true
	}
	if err = os.Rename(stage, destination); err != nil {
		if replaced {
			err = errors.Join(err, os.Rename(previous, destination))
		}
		return err
	}
	return os.RemoveAll(previous)
}
