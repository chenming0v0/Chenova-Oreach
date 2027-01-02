// SPDX-License-Identifier: AGPL-3.0-only
package bridge

import (
	"strings"
	"testing"
	"unicode/utf8"
)

func TestOreachHostname(t *testing.T) {
	cases := []struct{ input, want string }{
		{"ci-a", "ci-a-mofo"},
		{" ci-a ", "ci-a-mofo"},
		{"ci-a-mofo", "ci-a-mofo"},
		{"ci-a-MOFO", "ci-a-mofo"},
		{"ci-a-mofo-mofo", "ci-a-mofo"},
		{"", ""},
		{"  ", ""},
		{strings.Repeat("a", 63), strings.Repeat("a", 58) + "-mofo"},
		{strings.Repeat("a", 57) + "电脑", strings.Repeat("a", 57) + "-mofo"},
		{strings.Repeat("电", 30), strings.Repeat("电", 19) + "-mofo"},
	}
	for _, tc := range cases {
		if got := oreachHostname(tc.input); got != tc.want || !utf8.ValidString(got) || len(got) > 63 {
			t.Errorf("oreachHostname(%q) = %q, want %q", tc.input, got, tc.want)
		}
	}
	for hostname, want := range map[string]bool{
		"ci-a-mofo": true, "ci-a-MOFO": true, "ci-a-mofo.": true,
		"ci-a": false, "ci-a-mofo-backup": false,
	} {
		if got := isOreachHostname(hostname); got != want {
			t.Errorf("isOreachHostname(%q) = %v, want %v", hostname, got, want)
		}
	}
}

func TestIsLegacyWindowsHostname(t *testing.T) {
	for hostname, want := range map[string]bool{
		"oreach-windows":         true,
		"oreach-windows-mofo":    true,
		"OREACH-WINDOWS-MOFO":    true,
		" oreach-windows-mofo. ": true,
		"oreach-HEI1491-mofo":    false,
		"oreach-windows-2-mofo":  false,
		"my-pc-mofo":             false,
		"":                       false,
	} {
		if got := isLegacyWindowsHostname(hostname); got != want {
			t.Errorf("isLegacyWindowsHostname(%q) = %v, want %v", hostname, got, want)
		}
	}
}
