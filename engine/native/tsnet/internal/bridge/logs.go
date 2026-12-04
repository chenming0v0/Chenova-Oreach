// SPDX-License-Identifier: AGPL-3.0-only
package bridge

import (
	"fmt"
	"os"
	"path/filepath"
	"sync"
)

var androidLogDir struct {
	sync.Mutex
	path string
}

// Tailscale 的 logpolicy.LogsDir 不读取 tsnet.Server.Dir；Android 必须显式提供进程级日志目录。
func configureAndroidLogDir(stateDir string) error {
	androidLogDir.Lock()
	defer androidLogDir.Unlock()
	if androidLogDir.path != "" {
		return nil
	}

	dir := filepath.Join(stateDir, "logs")
	if err := os.MkdirAll(dir, 0700); err != nil {
		return fmt.Errorf("create tsnet logs directory: %w", err)
	}
	if err := os.Chmod(dir, 0700); err != nil {
		return fmt.Errorf("secure tsnet logs directory: %w", err)
	}
	probe, err := os.CreateTemp(dir, ".write-check-")
	if err != nil {
		return fmt.Errorf("check tsnet logs directory: %w", err)
	}
	probeName := probe.Name()
	if err := probe.Close(); err != nil {
		_ = os.Remove(probeName)
		return fmt.Errorf("close tsnet logs directory check: %w", err)
	}
	if err := os.Remove(probeName); err != nil {
		return fmt.Errorf("remove tsnet logs directory check: %w", err)
	}
	if err := os.Setenv("TS_LOGS_DIR", dir); err != nil {
		return fmt.Errorf("set tsnet logs directory: %w", err)
	}
	androidLogDir.path = dir
	return nil
}
