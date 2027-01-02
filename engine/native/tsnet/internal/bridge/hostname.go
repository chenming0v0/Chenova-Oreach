// SPDX-License-Identifier: AGPL-3.0-only
package bridge

import (
	"os"
	"path/filepath"
	"strings"
	"unicode/utf8"

	"tailscale.com/atomicfile"
)

const hostnameOverrideFile = "oreach-hostname"

func validHostname(hostname string) bool {
	return hostname != "" && len(hostname) <= 63 && !strings.ContainsAny(hostname, " /\\\r\n")
}

// 创建和改名统一补上设备标识，并为后缀预留 Tailscale 主机名长度。
func oreachHostname(hostname string) string {
	base := strings.TrimSpace(hostname)
	if base == "" {
		return ""
	}
	for strings.HasSuffix(strings.ToLower(base), oreachDeviceSuffix) {
		base = base[:len(base)-len(oreachDeviceSuffix)]
	}
	limit := 63 - len(oreachDeviceSuffix)
	if len(base) > limit {
		end := limit
		for end > 0 && !utf8.RuneStart(base[end]) {
			end--
		}
		base = base[:end]
	}
	base = strings.TrimRight(base, "-")
	if base == "" {
		base = "oreach"
	}
	return base + oreachDeviceSuffix
}

func isOreachHostname(hostname string) bool {
	return strings.HasSuffix(strings.ToLower(strings.TrimSuffix(hostname, ".")), oreachDeviceSuffix)
}

func isLegacyWindowsHostname(hostname string) bool {
	normalized := strings.ToLower(strings.TrimSuffix(strings.TrimSpace(hostname), "."))
	return normalized == "oreach-windows" || normalized == "oreach-windows-mofo"
}

func readHostnameOverride(dir string) (string, bool, error) {
	data, err := os.ReadFile(filepath.Join(dir, hostnameOverrideFile))
	if os.IsNotExist(err) {
		return "", false, nil
	}
	if err != nil || !validHostname(string(data)) {
		return "", false, fail("io")
	}
	return string(data), true, nil
}

func writeHostnameOverride(dir, hostname string) error {
	return atomicfile.WriteFile(filepath.Join(dir, hostnameOverrideFile), []byte(hostname), 0600)
}

func restoreHostnameOverride(dir, hostname string, existed bool) error {
	path := filepath.Join(dir, hostnameOverrideFile)
	if existed {
		return writeHostnameOverride(dir, hostname)
	}
	if err := os.Remove(path); err != nil && !os.IsNotExist(err) {
		return err
	}
	return nil
}
