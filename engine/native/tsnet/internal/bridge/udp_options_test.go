// SPDX-License-Identifier: AGPL-3.0-only
package bridge

import (
	"net"
	"testing"
	"time"

	"gvisor.dev/gvisor/pkg/tcpip"
	"gvisor.dev/gvisor/pkg/tcpip/adapters/gonet"
	"gvisor.dev/gvisor/pkg/tcpip/header"
	"gvisor.dev/gvisor/pkg/tcpip/link/loopback"
	"gvisor.dev/gvisor/pkg/tcpip/network/ipv4"
	"gvisor.dev/gvisor/pkg/tcpip/stack"
	"gvisor.dev/gvisor/pkg/tcpip/transport/udp"
)

// 使用与 TS 相同的用户态 UDP 栈，复现接收线程被短暂延后时的关键帧突发。
func TestUDPVideoBurst(t *testing.T) {
	for _, tuned := range []bool{false, true} {
		t.Run(map[bool]string{false: "upstream-default", true: "production-buffer"}[tuned], func(t *testing.T) {
			s := stack.New(stack.Options{NetworkProtocols: []stack.NetworkProtocolFactory{ipv4.NewProtocol},
				TransportProtocols: []stack.TransportProtocolFactory{udp.NewProtocol}, HandleLocal: true})
			defer func() { s.Close(); s.Wait() }()
			check := func(err tcpip.Error) {
				t.Helper()
				if err != nil {
					t.Fatal(err.String())
				}
			}
			check(s.CreateNIC(1, loopback.New()))
			addr := tcpip.AddrFrom4([4]byte{127, 0, 0, 1})
			check(s.AddProtocolAddress(1, tcpip.ProtocolAddress{Protocol: ipv4.ProtocolNumber, AddressWithPrefix: addr.WithPrefix()}, stack.AddressProperties{}))
			s.SetRouteTable([]tcpip.Route{{Destination: header.IPv4EmptySubnet, NIC: 1}})
			target := tcpip.FullAddress{NIC: 1, Addr: addr, Port: 47998}
			rx, err := gonet.DialUDP(s, &target, nil, ipv4.ProtocolNumber)
			if err != nil {
				t.Fatal(err)
			}
			defer rx.Close()
			tx, err := gonet.DialUDP(s, nil, &target, ipv4.ProtocolNumber)
			if err != nil {
				t.Fatal(err)
			}
			defer tx.Close()
			if tuned {
				if err := configureUDP(rx); err != nil {
					t.Fatal(err)
				}
			}
			r := NewRuntime()
			socket := newResource(nil)
			socket.udp, socket.packet = true, rx
			id, err := r.add(0, socket)
			if err != nil {
				t.Fatal(err)
			}
			defer r.Close(id)
			payload := make([]byte, 1024)
			for i := 0; i < 600; i++ {
				if _, err := tx.Write(payload); err != nil {
					t.Fatal(err)
				}
			}
			if err := rx.SetReadDeadline(time.Now().Add(30 * time.Millisecond)); err != nil {
				t.Fatal(err)
			}
			received := 0
			for {
				_, err := rx.Read(payload)
				if err != nil {
					if e, ok := err.(net.Error); ok && e.Timeout() {
						break
					}
					t.Fatal(err)
				}
				received++
			}
			stats, err := r.udpStatistics(id)
			if err != nil {
				t.Fatal(err)
			}
			if tuned && (received != 600 || stats.ReceiveDropped != 0 || stats.ReceiveBufferBytes != udpReceiveBufferBytes) {
				t.Fatalf("received=%d stats=%+v", received, stats)
			}
			if !tuned && (received >= 600 || stats.ReceiveDropped == 0) {
				t.Fatalf("默认缓冲未复现丢包: received=%d stats=%+v", received, stats)
			}
			t.Logf("received=%d dropped=%d buffer=%d", received, stats.ReceiveDropped, stats.ReceiveBufferBytes)
		})
	}
}
