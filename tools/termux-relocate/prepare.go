// SPDX-License-Identifier: GPL-3.0-only
package main

import (
	"fmt"
	"io"
	"io/fs"
	"os"
	"path/filepath"
	"strings"
	"sync"
)

func run(args []string) error {
	if len(args) == 6 && args[0] == "bootstrap" {
		if args[1] != target {
			return fmt.Errorf("applicationId %q differs from the package relocator's %q", args[1], target)
		}
		return bootstrap(args[2], args[3], args[4], args[5])
	}
	if len(args) < 3 || (args[1] != "true" && args[1] != "false") {
		return fmt.Errorf("expected a work directory, recursive flag and dpkg arguments")
	}
	return prepare(args[0], args[1] == "true", args[2:], os.Stdout)
}

// prepare receives a fresh per-invocation directory from the dpkg wrapper.
// Use temporary links as inputs. relocateDeb replaces a *link* with a new
// archive using rename, never the original file in APT's cache or a project.
func prepare(work string, recursive bool, args []string, out io.Writer) error {
	workInfo, err := os.Stat(work)
	if err != nil {
		return err
	}
	argv := append([]string(nil), args...)
	var jobs []string
	link := func(src, dst string) error {
		abs, err := filepath.Abs(src)
		if err != nil {
			return err
		}
		if err := os.Symlink(abs, dst); err != nil {
			return err
		}
		jobs = append(jobs, dst)
		return nil
	}

	options := true
	for i, arg := range args {
		if options && arg == "--" {
			options = false
			continue
		}
		if (options && strings.HasPrefix(arg, "-")) || (!recursive && !strings.HasSuffix(arg, ".deb")) {
			continue
		}
		info, err := os.Stat(arg)
		if err != nil {
			continue // Let dpkg report invalid or missing arguments as usual.
		}
		dst := filepath.Join(work, fmt.Sprintf("%06d", i))
		switch {
		case info.Mode().IsRegular() && strings.HasSuffix(arg, ".deb"):
			// Keep the original basename for APT's progress/error reporting.
			if err := os.Mkdir(dst, 0700); err != nil {
				return err
			}
			argv[i] = filepath.Join(dst, filepath.Base(arg))
			if err := link(arg, argv[i]); err != nil {
				return err
			}
		case recursive && info.IsDir():
			// Large APT transactions pass a directory of symlinks, in order.
			// Do not follow directory links into unrelated trees.
			root, err := filepath.EvalSymlinks(arg)
			if err != nil {
				return err
			}
			if err := os.Mkdir(dst, 0700); err != nil {
				return err
			}
			err = filepath.WalkDir(root, func(path string, d fs.DirEntry, err error) error {
				if err != nil {
					return err
				}
				if d.IsDir() {
					dirInfo, err := d.Info()
					if err != nil {
						return err
					}
					if os.SameFile(dirInfo, workInfo) {
						return filepath.SkipDir
					}
					return nil
				}
				if !strings.HasSuffix(path, ".deb") {
					return nil
				}
				st, err := os.Stat(path)
				if err != nil {
					return err
				}
				if !st.Mode().IsRegular() {
					return nil
				}
				return link(path, filepath.Join(dst, fmt.Sprintf("%09d.deb", len(jobs))))
			})
			if err != nil {
				return err
			}
			argv[i] = dst
		}
	}

	rw := packageRewriter()
	// Bound concurrent decompressors on memory-constrained phones.
	var wg sync.WaitGroup
	errs := make([]error, len(jobs))
	for i := 0; i < min(len(jobs), 2); i++ {
		wg.Add(1)
		go func(worker int) {
			defer wg.Done()
			for j := worker; j < len(jobs); j += 2 {
				_, errs[j] = relocateDeb(jobs[j], rw)
			}
		}(i)
	}
	wg.Wait()
	for i, err := range errs {
		if err != nil {
			src, _ := os.Readlink(jobs[i])
			return fmt.Errorf("cannot adapt %s: %w", src, err)
		}
	}

	// Preserve boundaries even for filenames containing whitespace or newlines.
	_, err = io.WriteString(out, strings.Join(argv, "\x00")+"\x00")
	return err
}
