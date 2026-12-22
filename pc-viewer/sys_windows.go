package main

import (
	"os"
	"os/exec"
	"path/filepath"
	"syscall"
)

// No black console windows for ADB.
func hide(c *exec.Cmd) { c.SysProcAttr = &syscall.SysProcAttr{HideWindow: true, CreationFlags: 0x08000000} }

func browsers() []string {
	var out []string
	for _, base := range []string{os.Getenv("ProgramFiles(x86)"), os.Getenv("ProgramFiles"), os.Getenv("LocalAppData")} {
		if base != "" {
			out = append(out, filepath.Join(base, `Microsoft\Edge\Application\msedge.exe`), filepath.Join(base, `Google\Chrome\Application\chrome.exe`), filepath.Join(base, `BraveSoftware\Brave-Browser\Application\brave.exe`))
		}
	}
	return out
}
func openDefault(url string) error { return exec.Command("rundll32", "url.dll,FileProtocolHandler", url).Start() }
