// SPDX-License-Identifier: AGPL-3.0-only
package bridge

import "gvisor.dev/gvisor/pkg/tcpip/adapters/gonet"

type udpOptions interface {
	SetReadBuffer(int) error
	ReceiveBufferStats() (int64, uint64)
}

// 构建遗漏固定扩展时在编译阶段报错，避免悄悄恢复到小缓冲。
var _ udpOptions = (*gonet.UDPConn)(nil)

const udpReceiveBufferBytes = 4 * 1024 * 1024

// 缓冲按需占用内存；收包线程短暂停顿时保留关键帧突发，不预先分配 4 MiB。
func configureUDP(connection any) error {
	udp, ok := connection.(udpOptions)
	if !ok {
		return fail("unsupported")
	}
	return udp.SetReadBuffer(udpReceiveBufferBytes)
}

type UDPStatistics struct {
	ReceiveBufferBytes int64  `json:"receive_buffer_bytes"`
	ReceiveDropped     uint64 `json:"receive_dropped"`
}

func (r *Runtime) udpStatistics(id uint64) (UDPStatistics, error) {
	s, err := r.resource(id)
	if err != nil {
		return UDPStatistics{}, err
	}
	var connection any = s.conn
	if s.packet != nil {
		connection = s.packet
	}
	udp, ok := connection.(udpOptions)
	if !s.udp || !ok {
		return UDPStatistics{}, fail("unsupported")
	}
	size, dropped := udp.ReceiveBufferStats()
	return UDPStatistics{size, dropped}, nil
}
