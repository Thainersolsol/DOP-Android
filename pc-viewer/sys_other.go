//go:build !windows

package main

import (
	"os/exec"
	"runtime"
)

func hide(c *exec.Cmd) {}
func browsers() []string {
	return []string{"google-chrome", "google-chrome-stable", "microsoft-edge", "microsoft-edge-stable", "brave-browser", "chromium", "chromium-browser", "/opt/google/chrome/chrome", "/snap/bin/chromium"}
}
func openDefault(url string) error {
	if runtime.GOOS == "darwin" {
		return exec.Command("open", url).Start()
	}
	return exec.Command("xdg-open", url).Start()
}
