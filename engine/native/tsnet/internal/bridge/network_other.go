// SPDX-License-Identifier: AGPL-3.0-only
//go:build !android

package bridge

func platformReady() error             { return nil }
func updateNetwork(NetworkState) error { return fail("unsupported_platform") }
