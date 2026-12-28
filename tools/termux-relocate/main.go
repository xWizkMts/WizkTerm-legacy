// SPDX-License-Identifier: GPL-3.0-only

// The build host and the Android helper must use exactly the same relocation rules.
package main

import (
	"fmt"
	"os"
)

const (
	original = "com.termux"
	target   = "w.wizkterm"
	prefix   = "/data/data/" + target + "/files/usr"
)

func packageRewriter() *rewriter {
	// These names refer to classes inside archives, not to the app's data directory.
	return newRewriter(original, target, []string{".termuxam", ".x11."},
		[]string{"apk", "jar", "zip", "aar", "whl", "dex", "jmod", "gpg", "deb", "gz", "xz", "bz2", "zst"})
}

func main() {
	if len(original) != len(target) {
		fmt.Fprintln(os.Stderr, "WizkTerm requires a 10-byte Android application ID")
		os.Exit(1)
	}
	if err := run(os.Args[1:]); err != nil {
		fmt.Fprintln(os.Stderr, "WizkTerm:", err)
		os.Exit(1)
	}
}
