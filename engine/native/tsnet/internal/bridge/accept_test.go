// SPDX-License-Identifier: AGPL-3.0-only
package bridge

import (
	"context"
	"net"
	"testing"
)

// Done 在 select 时尚未就绪，随后 Err 模拟连接交接后才发生的到期或取消。
type acceptHandoffContext struct {
	context.Context
	done chan struct{}
	err  error
}

func (c acceptHandoffContext) Done() <-chan struct{} { return c.done }
func (c acceptHandoffContext) Err() error {
	select {
	case <-c.done:
	default:
		close(c.done)
	}
	return c.err
}

func TestAcceptSettlesHandoffAtPollDeadline(t *testing.T) {
	for _, test := range []struct {
		name   string
		err    error
		closed bool
	}{
		{"poll deadline", context.DeadlineExceeded, false},
		{"explicit cancellation", context.Canceled, true},
	} {
		t.Run(test.name, func(t *testing.T) {
			runtime := NewRuntime()
			n := &node{id: 1, runtime: runtime}
			runtime.entries[n.id] = entry{value: n}
			runtime.next = n.id
			listener := newResource(n)
			var err error
			listener.listener, err = net.Listen("tcp", "127.0.0.1:0")
			if err != nil {
				t.Fatal(err)
			}
			defer listener.Close()
			listener.accepted = make(chan *resource, 1)
			registered, err := runtime.register(n, listener, n.epoch)
			if err != nil {
				t.Fatal(err)
			}
			incoming := newResource(n)
			conn, peer := net.Pipe()
			incoming.conn = conn
			defer incoming.Close()
			defer peer.Close()
			listener.accepted <- incoming
			ctx := acceptHandoffContext{Context: context.Background(), done: make(chan struct{}), err: test.err}
			result, err := runtime.accept(ctx, registered.Handle)
			if test.closed {
				if err != context.Canceled || result.Handle != 0 {
					t.Fatalf("cancellation result = %+v, %v", result, err)
				}
				select {
				case <-incoming.done:
				default:
					t.Fatal("cancelled connection stayed open")
				}
				return
			}
			if err != nil {
				t.Fatalf("handed-off connection was lost at poll deadline: %v", err)
			}
			actual, err := runtime.resource(result.Handle)
			if err != nil || actual != incoming {
				t.Fatalf("registration did not retain the handed-off connection: %v", err)
			}
			select {
			case <-incoming.done:
				t.Fatal("handed-off connection was closed")
			default:
			}
		})
	}
}
