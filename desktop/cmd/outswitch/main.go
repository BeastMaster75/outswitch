// Command outswitch is a placeholder for the v0.1 CLI (issue #10). It exists so
// scripts/gates.sh proves the module cross-compiles for linux and windows.
package main

import (
	"fmt"
	"os"
)

func main() {
	fmt.Fprintln(os.Stderr, "usage: outswitch <command> [args]")
	os.Exit(2)
}
