// SPDX-License-Identifier: AGPL-3.0-only
package bridge

import (
	"os"
	"path/filepath"
	"testing"

	"tailscale.com/logpolicy"
	"tailscale.com/types/logger"
)

func TestConfigureAndroidLogDir(t *testing.T) {
	oldEnv, hadEnv := os.LookupEnv("TS_LOGS_DIR")
	oldPath := androidLogDir.path
	t.Cleanup(func() {
		androidLogDir.Lock()
		androidLogDir.path = oldPath
		androidLogDir.Unlock()
		if hadEnv {
			_ = os.Setenv("TS_LOGS_DIR", oldEnv)
		} else {
			_ = os.Unsetenv("TS_LOGS_DIR")
		}
	})
	androidLogDir.Lock()
	androidLogDir.path = ""
	androidLogDir.Unlock()

	stateDir := t.TempDir()
	if err := configureAndroidLogDir(stateDir); err != nil {
		t.Fatal(err)
	}
	want := filepath.Join(stateDir, "logs")
	if got := os.Getenv("TS_LOGS_DIR"); got != want {
		t.Fatalf("TS_LOGS_DIR = %q, want %q", got, want)
	}
	if got := logpolicy.LogsDir(logger.Discard); got != want {
		t.Fatalf("Tailscale selected log directory %q, want %q", got, want)
	}
	info, err := os.Stat(want)
	if err != nil || !info.IsDir() {
		t.Fatalf("log directory missing or invalid: info=%v err=%v", info, err)
	}
	entries, err := os.ReadDir(want)
	if err != nil || len(entries) != 0 {
		t.Fatalf("write check was not cleaned up: entries=%v err=%v", entries, err)
	}
	if err := configureAndroidLogDir(t.TempDir()); err != nil {
		t.Fatalf("process-wide log directory should remain stable: %v", err)
	}
	if got := os.Getenv("TS_LOGS_DIR"); got != want {
		t.Fatalf("second node changed TS_LOGS_DIR: got %q, want %q", got, want)
	}
}

func TestConfigureAndroidLogDirRejectsUnwritableLocation(t *testing.T) {
	oldEnv, hadEnv := os.LookupEnv("TS_LOGS_DIR")
	oldPath := androidLogDir.path
	t.Cleanup(func() {
		androidLogDir.Lock()
		androidLogDir.path = oldPath
		androidLogDir.Unlock()
		if hadEnv {
			_ = os.Setenv("TS_LOGS_DIR", oldEnv)
		} else {
			_ = os.Unsetenv("TS_LOGS_DIR")
		}
	})
	androidLogDir.Lock()
	androidLogDir.path = ""
	androidLogDir.Unlock()

	file := filepath.Join(t.TempDir(), "not-a-directory")
	if err := os.WriteFile(file, []byte("x"), 0600); err != nil {
		t.Fatal(err)
	}
	if err := configureAndroidLogDir(file); err == nil {
		t.Fatal("regular file must be rejected as the log directory")
	}
	if got, ok := os.LookupEnv("TS_LOGS_DIR"); ok && (!hadEnv || got != oldEnv) {
		t.Fatalf("failed configuration changed TS_LOGS_DIR to %q", got)
	}
}
