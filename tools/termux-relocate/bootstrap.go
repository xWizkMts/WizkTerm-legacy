// SPDX-License-Identifier: GPL-3.0-only
package main

import (
	"archive/zip"
	"crypto/md5"
	_ "embed"
	"encoding/hex"
	"fmt"
	"io"
	"os"
	"path"
	"path/filepath"
	"strings"
)

//go:embed dpkg
var wrapper string

const amPath = "libexec/termux-am/am.apk"

// bootstrap runs on the build host only. The downloaded zip stays pristine
// so Gradle can use the pinned upstream digest for subsequent builds.
func bootstrap(input, output, helper, am string) error {
	src, err := zip.OpenReader(input)
	if err != nil {
		return err
	}
	defer src.Close()
	binary, err := os.ReadFile(helper)
	if err != nil {
		return err
	}
	amAPK, err := os.ReadFile(am)
	if err != nil {
		return err
	}

	if err := os.MkdirAll(filepath.Dir(output), 0755); err != nil {
		return err
	}
	tmp, err := os.CreateTemp(filepath.Dir(output), "bootstrap-*.tmp")
	if err != nil {
		return err
	}
	defer os.Remove(tmp.Name())
	defer tmp.Close()
	out := zip.NewWriter(tmp)
	if err := writeBootstrap(&src.Reader, out, binary, amAPK); err != nil {
		return err
	}
	if err := out.Close(); err != nil {
		return err
	}
	if err := tmp.Close(); err != nil {
		return err
	}
	return os.Rename(tmp.Name(), output)
}

func writeBootstrap(src *zip.Reader, out *zip.Writer, binary, amAPK []byte) error {
	rw := packageRewriter()
	written := make(map[string]bool)
	write := func(name string, data []byte) error {
		if written[name] {
			return fmt.Errorf("duplicate bootstrap path %s", name)
		}
		written[name] = true
		w, err := out.Create(name)
		if err != nil {
			return err
		}
		_, err = w.Write(data)
		return err
	}

	// Keep these three files first. AptEnvironment reads just this part of
	// the APK's existing asset, even when the full bootstrap is very large.
	if err := write("libexec/wizkterm/relocate-debs", binary); err != nil {
		return err
	}
	if err := write(amPath, amAPK); err != nil {
		return err
	}
	if err := write("bin/dpkg", []byte(strings.ReplaceAll(wrapper, "@PREFIX@", prefix))); err != nil {
		return err
	}

	sums := make(map[string]string)
	type manifest struct {
		name string
		data []byte
	}
	var manifests []manifest
	for _, f := range src.File {
		name := strings.TrimPrefix(f.Name, "./")
		if name == "" {
			continue
		}
		if path.IsAbs(name) || strings.Contains("/"+name+"/", "/../") {
			return fmt.Errorf("unexpected bootstrap path %q", name)
		}
		name = strings.ReplaceAll(name, original, target)
		if f.FileInfo().IsDir() {
			if err := write(name, nil); err != nil {
				return err
			}
			continue
		}
		in, err := f.Open()
		if err != nil {
			return err
		}
		data, err := io.ReadAll(in)
		in.Close()
		if err != nil {
			return err
		}
		if !rw.skipExt[strings.ToLower(strings.TrimPrefix(path.Ext(name), "."))] {
			rw.rewriteAll(data)
		}
		if strings.HasPrefix(name, "var/lib/dpkg/info/") && strings.HasSuffix(name, ".md5sums") {
			manifests = append(manifests, manifest{name, data})
			continue
		}
		digest := md5.Sum(data)
		sums[strings.TrimPrefix(prefix, "/")+"/"+name] = hex.EncodeToString(digest[:])

		// The original files remain owned by their packages. Future upgrades
		// will unpack them to the same .distrib locations.
		if name == "bin/dpkg" || name == amPath {
			name += ".distrib"
		}
		if err := write(name, data); err != nil {
			return err
		}
	}
	for _, m := range manifests {
		replaceSums(m.data, sums)
		if err := write(m.name, m.data); err != nil {
			return err
		}
	}

	for _, name := range []string{"bin/dpkg.distrib", amPath + ".distrib", "bin/bash", "bin/apt",
		"SYMLINKS.txt", "var/lib/dpkg/status", "etc/apt/sources.list"} {
		if !written[name] {
			return fmt.Errorf("missing %s in upstream APT bootstrap", name)
		}
	}
	// Seed dpkg's local diversions in this new database only. write rejects
	// any future upstream bootstrap that already has a diversions database.
	var diversions strings.Builder
	for _, name := range []string{"bin/dpkg", amPath} {
		file := prefix + "/" + name
		fmt.Fprintf(&diversions, "%s\n%s.distrib\n:\n", file, file)
	}
	return write("var/lib/dpkg/diversions", []byte(diversions.String()))
}
