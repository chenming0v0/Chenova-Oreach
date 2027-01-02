// SPDX-License-Identifier: AGPL-3.0-only
package bridge

import (
	"context"
	"errors"
	"net"
	"syscall"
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

func TestPublicErrorConnectionRefusedAndStandardCodes(t *testing.T) {
	if got := publicError(syscall.ECONNREFUSED).Code; got != "connection_refused" {
		t.Errorf("ECONNREFUSED: got %s, want connection_refused", got)
	}
	if got := publicError(context.DeadlineExceeded).Code; got != "timeout" {
		t.Errorf("DeadlineExceeded: got %s, want timeout", got)
	}
	if got := publicError(net.ErrClosed).Code; got != "closed" {
		t.Errorf("ErrClosed: got %s, want closed", got)
	}
	if got := publicError(errors.New("generic failure")).Code; got != "io" {
		t.Errorf("generic: got %s, want io", got)
	}
	refused := errors.New((&tcpip.ErrConnectionRefused{}).String())
	for _, test := range []struct {
		op      string
		network string
		err     error
		want    string
	}{
		{"dial", "tcp", refused, "connection_refused"},
		{"dial", "tcp", errors.New("connect: connection refused"), "connection_refused"},
		{"dial", "tcp", errors.New("Connection Refused"), "connection_refused"},
		{"dial", "udp", refused, "io"},
		{"read", "tcp", refused, "io"},
		{"dial", "tcp", errors.New("network is unreachable"), "io"},
	} {
		err := &net.OpError{Op: test.op, Net: test.network, Err: test.err}
		if got := publicError(err).Code; got != test.want {
			t.Errorf("%s/%s %v: got %s, want %s", test.op, test.network, test.err, got, test.want)
		}
	}
}
