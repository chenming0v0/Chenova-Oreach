// SPDX-License-Identifier: AGPL-3.0-only
package bridge

import (
	"bytes"
	"context"
	"net"
	"testing"
	"time"

	"tailscale.com/tstest/integration"
	"tailscale.com/types/logger"
)

func TestAssistDatagramBoundariesAndClose(t *testing.T) {
	region := integration.RunDERPAndSTUN(t, logger.Discard, "127.0.0.1").Regions[1]
	sockets := make([]*net.UDPConn, 2)
	for i := range sockets {
		s, err := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
		if err != nil {
			t.Fatal(err)
		}
		t.Cleanup(func() { s.Close() })
		sockets[i] = s
	}
	port := func(i int) uint16 { return uint16(sockets[i].LocalAddr().(*net.UDPAddr).Port) }
	r := NewRuntime()
	ctx, cancel := context.WithTimeout(context.Background(), 25*time.Second)
	defer cancel()
	raw, err := r.assist(ctx, Request{Op: "assist_key"})
	if err != nil {
		t.Fatal(err)
	}
	key := raw.(assistResult)
	defer r.Close(key.Handle)
	raw, err = r.listenAssist(ctx, Request{PeerID: key.PublicKey, Port: port(1)}, region)
	if err != nil {
		t.Fatal(err)
	}
	host := raw.(assistResult)
	defer r.Close(host.Handle)
	raw, err = r.assist(ctx, Request{Op: "assist_connect", Handle: key.Handle, Address: host.Address, Port: port(0)})
	if err != nil {
		t.Fatal(err)
	}
	client := raw.(assistResult)
	for i, target := range []uint16{client.Port, host.Port} {
		dest := &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1), Port: int(target)}
		other := sockets[1-i]
		for _, size := range []int{1, 1232, 1233, 1452, 2048} {
			data := bytes.Repeat([]byte{byte(i + size)}, size)
			buf := make([]byte, size+1)
			var received int
			deadline := time.Now().Add(3 * time.Second)
			for time.Now().Before(deadline) {
				if _, err := sockets[i].WriteToUDP(data, dest); err != nil {
					t.Fatal(err)
				}
				other.SetReadDeadline(time.Now().Add(250 * time.Millisecond))
				received, _, err = other.ReadFromUDP(buf)
				if err == nil {
					break
				}
			}
			if err != nil || !bytes.Equal(buf[:received], data) {
				t.Fatalf("方向 %d 长度 %d 接收 %d: %v", i, size, received, err)
			}
		}
	}
	r.Close(host.Handle)
	r.Close(key.Handle)
	if len(r.entries) != 0 {
		t.Fatal("临时线路句柄未回收")
	}
}
