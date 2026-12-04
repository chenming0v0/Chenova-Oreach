// SPDX-License-Identifier: AGPL-3.0-only
package bridge

import (
	"bytes"
	"errors"
	"fmt"
	"net"
	"net/netip"
	"syscall"
	"testing"
	"time"

	"gvisor.dev/gvisor/pkg/tcpip"
)

// 由真实testcontrol双节点用例调用，覆盖拨号和accept两侧的官方TCP连接。
func verifyHalfClose(t *testing.T, r *Runtime, client, server uint64) {
	t.Helper()
	c := invoke[HandleResult](t, r, Request{Op: "cancel_new"})
	defer r.Close(c.Handle)
	invoke[struct{}](t, r, Request{Op: "cancel", Handle: c.Handle})
	if err := r.ShutdownWrite(client, 1000, c.Handle); err == nil || publicError(err).Code != "canceled" {
		t.Fatalf("已取消FIN错误: %v", err)
	}
	request := []byte("request\x00before-fin")
	if n, err := r.Write(client, request, "", 3000, 0); err != nil || n != len(request) {
		t.Fatalf("取消FIN不应改变可写状态: %d %v", n, err)
	}
	for range 2 {
		if err := r.ShutdownWrite(client, 3000, 0); err != nil {
			t.Fatal(err)
		}
	}
	received, _ := readMessage(t, r, server, len(request), "tcp")
	if !bytes.Equal(received, request) {
		t.Fatal("FIN前字节不一致")
	}
	if n, _, err := r.Read(server, make([]byte, 8), 3000, 0); err != nil || n != 0 {
		t.Fatalf("未收到真实FIN: %d %v", n, err)
	}
	if _, err := r.Write(client, []byte("late"), "", 1000, 0); err == nil || publicError(err).Code != "write_closed" {
		t.Fatalf("FIN后写入未拒绝: %v", err)
	}
	response := []byte("response\x00after-eof")
	if n, err := r.Write(server, response, "", 3000, 0); err != nil || n != len(response) {
		t.Fatalf("EOF后反向写入失败: %d %v", n, err)
	}
	for range 2 {
		if err := r.ShutdownWrite(server, 3000, 0); err != nil {
			t.Fatal(err)
		}
	}
	received, _ = readMessage(t, r, client, len(response), "tcp")
	if !bytes.Equal(received, response) {
		t.Fatal("反向响应字节不一致")
	}
	if n, _, err := r.Read(client, make([]byte, 8), 3000, 0); err != nil || n != 0 {
		t.Fatalf("反向FIN丢失: %d %v", n, err)
	}
}

func TestShutdownWriteQueueBudgetCancellationAndClose(t *testing.T) {
	for _, ending := range []string{"cancel", "close", "stop"} {
		t.Run(ending, func(t *testing.T) {
			r := NewRuntime()
			id := makeNode(t, r, t.TempDir(), "fin-queue", "https://controlplane.tailscale.com")
			n, _ := r.getNode(id)
			// 仅复现封装排队，不冒充FIN网络验收；真实FIN由上面的两节点用例验证。
			left, right := net.Pipe()
			defer right.Close()
			s := newResource(n)
			s.conn = left
			h, err := r.register(n, s, 0)
			if err != nil {
				t.Fatal(err)
			}
			defer r.Close(h.Handle)
			s.writeGate <- struct{}{}
			defer func() { <-s.writeGate }()
			if err := r.ShutdownWrite(h.Handle, 20, 0); err == nil || publicError(err).Code != "timeout" {
				t.Fatalf("写锁预算失效: %v", err)
			}
			c := invoke[HandleResult](t, r, Request{Op: "cancel_new"})
			defer r.Close(c.Handle)
			finished := make(chan error, 1)
			go func() { finished <- r.ShutdownWrite(h.Handle, 5000, c.Handle) }()
			want := "canceled"
			switch ending {
			case "cancel":
				invoke[struct{}](t, r, Request{Op: "cancel", Handle: c.Handle})
			case "close":
				r.Close(h.Handle)
				want = "closed"
			case "stop":
				invoke[Snapshot](t, r, Request{Op: "stop", Handle: id, TimeoutMS: 1000})
				want = "closed"
			}
			select {
			case err := <-finished:
				if err == nil || (publicError(err).Code != want && !(want == "closed" && publicError(err).Code == "invalid_handle")) {
					t.Fatalf("排队未被%s中断: %v", ending, err)
				}
			case <-time.After(time.Second):
				t.Fatal("半关闭排队未被及时唤醒")
			}
		})
	}
}

func TestListenErrorDoesNotGuessGenericIO(t *testing.T) {
	ap := netip.MustParseAddrPort("100.64.0.1:47989")
	local := tcpip.FullAddress{NIC: 1, Addr: tcpip.AddrFromSlice(ap.Addr().AsSlice()), Port: ap.Port()}
	for _, c := range []struct {
		network string
		err     error
		want    string
	}{
		{"tcp", fmt.Errorf("tsnet: listener already open for tcp, %s", ap), "address_in_use"},
		{"udp", fmt.Errorf("netstack: Bind(%v): %v", local, &tcpip.ErrPortInUse{}), "address_in_use"},
		{"tcp", fmt.Errorf("bind: %w", syscall.EADDRINUSE), "address_in_use"},
		{"tcp", errors.New("unrelated address already in use"), "io"},
		{"udp", errors.New("netstack: Bind(other): port is in use"), "io"},
		{"tcp", errors.New("tsnet: listener already open for tcp, 100.64.0.2:47989"), "io"},
	} {
		if got := publicError(listenError(c.err, c.network, ap)).Code; got != c.want {
			t.Fatalf("%s: got %s want %s", c.network, got, c.want)
		}
	}
}
