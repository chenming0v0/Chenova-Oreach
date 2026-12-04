// SPDX-License-Identifier: AGPL-3.0-only
package bridge

import "gvisor.dev/gvisor/pkg/tcpip/adapters/gonet"

// ShutdownWrite在既有写入完成后发送TCP FIN，保留同一连接的读方向。
func (r *Runtime) ShutdownWrite(id uint64, ms int, cancelID uint64) error {
	s, err := r.resource(id)
	if err != nil {
		return err
	}
	if s.udp {
		return fail("unsupported")
	}
	if s.conn == nil {
		return fail("invalid_handle")
	}
	ctx, cancel, err := r.context(Request{TimeoutMS: ms, CancelID: cancelID})
	if err != nil {
		return err
	}
	defer cancel()
	if err = acquire(ctx, s, s.writeGate); err != nil {
		return err
	}
	defer func() { <-s.writeGate }()
	if _, err = s.node.ioEpoch(); err != nil {
		return err
	}
	if err = ctx.Err(); err != nil {
		return err
	}
	if s.writeClosed {
		return nil
	}
	conn, ok := s.conn.(*gonet.TCPConn)
	if !ok {
		return fail("unsupported")
	}
	// 固定gVisor实现直接调用Endpoint.Shutdown(ShutdownWrite)，不等待对端ACK。
	// 预算与取消覆盖排队；提交FIN后成功返回，不将已提交操作改报取消。
	// 对端提前完成关闭时，写方向已经结束。
	if err = conn.CloseWrite(); err != nil && conn.RemoteAddr() != nil {
		return err
	}
	s.writeClosed = true
	return nil
}
