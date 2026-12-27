// SPDX-License-Identifier: AGPL-3.0-only
package bridge

import (
	"bytes"
	"net"
	"testing"
)

// 走真实回环 socket，检查媒体大缓冲、短缓冲丢整包及后续数据报边界。
func TestUDPReadBuffers(t *testing.T) {
	local, err := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { local.Close() })
	sender, err := net.DialUDP("udp4", nil, local.LocalAddr().(*net.UDPAddr))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { sender.Close() })
	r := NewRuntime()
	s := newResource(nil)
	s.udp, s.packet = true, local
	id, err := r.add(0, s)
	if err != nil {
		t.Fatal(err)
	}
	defer r.Close(id)
	read := func(payload []byte, buf []byte, truncated bool) {
		t.Helper()
		if _, err := sender.Write(payload); err != nil {
			t.Fatal(err)
		}
		n, from, err := r.Read(id, buf, 1000, 0)
		if truncated {
			if n != 0 || err == nil || publicError(err).Code != "buffer_too_small" {
				t.Fatalf("超长数据报返回 n=%d err=%v", n, err)
			}
			return
		}
		if err != nil || from != sender.LocalAddr().String() || n != len(payload) || !bytes.Equal(buf[:n], payload) {
			t.Fatalf("收包长度 %d，来源 %q，错误 %v", n, from, err)
		}
	}
	media := make([]byte, MaxIO)
	read(bytes.Repeat([]byte{1}, 1024), media, false)
	if s.udpScratch != nil {
		t.Fatal("完整媒体缓冲应由 socket 直接写入")
	}
	small := []byte{8, 9}
	read([]byte{1, 2, 3}, small, true)
	if !bytes.Equal(small, []byte{8, 9}) || len(s.udpScratch) != MaxIO {
		t.Fatal("短缓冲应完整丢弃数据报并保留复用空间")
	}
	scratch := &s.udpScratch[0]
	read([]byte{6, 7}, small, false)
	read(nil, small, false)
	if scratch != &s.udpScratch[0] {
		t.Fatal("同一 socket 应复用短缓冲的整包空间")
	}
}
