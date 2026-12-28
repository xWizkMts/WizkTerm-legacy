// SPDX-License-Identifier: GPL-3.0-only
package main

import (
	"archive/tar"
	"archive/zip"
	"bytes"
	"io"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestWizkTermBootstrap(t *testing.T) {
	const old = "/data/data/com.termux/files/usr"
	const originalShell = "\x7fELF\x00" + old + "/bin/sh\x00"
	const checksumFile = "var/lib/dpkg/info/bash.md5sums"
	const shell = "\x7fELF\x00" + prefix + "/bin/sh\x00"
	var input, output bytes.Buffer
	zw := zip.NewWriter(&input)
	for name, body := range map[string]string{
		"bin/":                  "",
		"bin/bash":              originalShell,
		"bin/apt":               old,
		"bin/dpkg":              "dpkg " + old,
		"bin/am":                "#!" + old + "/bin/sh\ncom.termux.termuxam.Am",
		amPath:                  "original com.termux apk",
		"SYMLINKS.txt":          old + "/bin/bash←./bin/sh\n",
		"etc/apt/sources.list":  "deb https://packages.termux.dev/apt/termux-main stable main",
		"etc/apt/key.gpg":       "binary com.termux",
		"var/lib/dpkg/status":   "Package: bash\n",
		"var/lib/dpkg/info/bash.list": old + "/bin/bash\n",
		checksumFile: md5sum([]byte(originalShell)) + "  " + old[1:] + "/bin/bash\n",
	} {
		f, err := zw.Create(name)
		if err != nil {
			t.Fatal(err)
		}
		if _, err := io.WriteString(f, body); err != nil {
			t.Fatal(err)
		}
	}
	if err := zw.Close(); err != nil {
		t.Fatal(err)
	}
	src, err := zip.NewReader(bytes.NewReader(input.Bytes()), int64(input.Len()))
	if err != nil {
		t.Fatal(err)
	}
	out := zip.NewWriter(&output)
	if err := writeBootstrap(src, out, []byte("helper"), []byte("local apk")); err != nil {
		t.Fatal(err)
	}
	if err := out.Close(); err != nil {
		t.Fatal(err)
	}
	result, err := zip.NewReader(bytes.NewReader(output.Bytes()), int64(output.Len()))
	if err != nil {
		t.Fatal(err)
	}
	for i, name := range []string{"libexec/wizkterm/relocate-debs", amPath, "bin/dpkg"} {
		if len(result.File) <= i || result.File[i].Name != name {
			t.Fatalf("expected repair entry %d to be %q", i, name)
		}
	}
	for name, want := range map[string]string{
		"bin/bash": shell,
		"bin/am": "#!" + prefix + "/bin/sh\ncom.termux.termuxam.Am",
		"bin/dpkg": strings.ReplaceAll(wrapper, "@PREFIX@", prefix),
		"bin/dpkg.distrib": "dpkg " + prefix,
		amPath: "local apk",
		amPath + ".distrib": "original com.termux apk",
		"libexec/wizkterm/relocate-debs": "helper",
		"etc/apt/key.gpg": "binary com.termux",
		"var/lib/dpkg/info/bash.list": prefix + "/bin/bash\n",
		"SYMLINKS.txt": prefix + "/bin/bash←./bin/sh\n",
		checksumFile: md5sum([]byte(shell)) + "  " + prefix[1:] + "/bin/bash\n",
		"var/lib/dpkg/diversions": prefix + "/bin/dpkg\n" + prefix + "/bin/dpkg.distrib\n:\n" +
			prefix + "/" + amPath + "\n" + prefix + "/" + amPath + ".distrib\n:\n",
	} {
		f, err := result.Open(name)
		if err != nil {
			t.Fatal(err)
		}
		b, err := io.ReadAll(f)
		f.Close()
		if err != nil || string(b) != want {
			t.Errorf("%s: %q, %v, want %q", name, b, err, want)
		}
	}
}

func sampleDeb(t *testing.T, id string) []byte {
	t.Helper()
	data := buildTar(t, tar.FormatGNU, []entry{{
		hdr: tar.Header{Name: "./data/data/" + id + "/files/usr/bin/demo", Mode: 0755},
		content: "#!/data/data/" + id + "/files/usr/bin/sh\n",
	}})
	control := buildTar(t, tar.FormatGNU, []entry{{
		hdr: tar.Header{Name: "./control", Mode: 0644},
		content: "Package: demo\nVersion: 1\nArchitecture: all\nDescription: Demo\n",
	}})
	var deb bytes.Buffer
	deb.WriteString(arMagic)
	for _, m := range []struct {
		name string
		body []byte
	}{{"debian-binary", []byte("2.0\n")}, {"control.tar", control}, {"data.tar", data}} {
		if err := writeArMember(&deb, m.name, int64(len(m.body)), bytes.NewReader(m.body)); err != nil {
			t.Fatal(err)
		}
	}
	return deb.Bytes()
}

func TestManualAndRecursiveInstallKeepInputs(t *testing.T) {
	src := filepath.Join(t.TempDir(), "file with spaces\n.deb")
	before := sampleDeb(t, original)
	if err := os.WriteFile(src, before, 0600); err != nil {
		t.Fatal(err)
	}
	work := t.TempDir()
	var args bytes.Buffer
	if err := prepare(work, false, []string{"--status-fd", "4", "-i", src}, &args); err != nil {
		t.Fatal(err)
	}
	argv := strings.Split(args.String(), "\x00")
	if len(argv) != 5 || argv[0] != "--status-fd" || argv[1] != "4" || argv[2] != "-i" || argv[4] != "" {
		t.Fatalf("arguments changed: %q", argv)
	}
	converted, err := os.ReadFile(argv[3])
	if err != nil || bytes.Equal(converted, before) {
		t.Fatalf("adapted file not created: %v", err)
	}
	batch := t.TempDir()
	for _, file := range []string{"000.deb", "001.deb"} {
		if err := os.Symlink(src, filepath.Join(batch, file)); err != nil {
			t.Fatal(err)
		}
	}
	args.Reset()
	if err := prepare(t.TempDir(), true, []string{"--unpack", "--recursive", batch}, &args); err != nil {
		t.Fatal(err)
	}
	dest := strings.Split(args.String(), "\x00")[2]
	files, err := os.ReadDir(dest)
	if err != nil || len(files) != 2 {
		t.Fatalf("missing batch packages: %v %v", files, err)
	}
	for _, file := range files {
		got, err := os.ReadFile(filepath.Join(dest, file.Name()))
		if err != nil || !bytes.Equal(got, converted) {
			t.Errorf("bad output for %q: %v", file.Name(), err)
		}
	}
	after, err := os.ReadFile(src)
	if err != nil || !bytes.Equal(before, after) {
		t.Fatal("source package changed")
	}
}

func TestRejectOldPrefixAndCorruptArchive(t *testing.T) {
	for _, data := range [][]byte{sampleDeb(t, "com.wizkterm"), []byte("not a deb"), []byte(arMagic + "truncated")} {
		src := filepath.Join(t.TempDir(), "old.deb")
		if err := os.WriteFile(src, data, 0600); err != nil {
			t.Fatal(err)
		}
		var args bytes.Buffer
		if err := prepare(t.TempDir(), false, []string{"-i", src}, &args); err == nil || args.Len() > 0 {
			t.Fatalf("forwarded invalid input: %q", args.String())
		}
	}
}
