// SPDX-License-Identifier: AGPL-3.0-only
package bridge

import (
	"errors"
	"net"
	"testing"

	"gvisor.dev/gvisor/pkg/tcpip"
)

func TestPublicErrorKeepsTCPWriteClosureDistinct(t *testing.T) {
	closed := errors.New((&tcpip.ErrClosedForSend{}).String())
	for _, test := range []struct {
		op      string
		network string
		err     error
		want    string
	}{
		{"write", "tcp", closed, "write_closed"},
		{"write", "udp", closed, "io"},
		{"read", "tcp", closed, "io"},
		{"write", "tcp", errors.New("network is unreachable"), "io"},
	} {
		err := &net.OpError{Op: test.op, Net: test.network, Err: test.err}
		if got := publicError(err).Code; got != test.want {
			t.Errorf("%s/%s %v: got %s, want %s", test.op, test.network, test.err, got, test.want)
		}
	}
}
