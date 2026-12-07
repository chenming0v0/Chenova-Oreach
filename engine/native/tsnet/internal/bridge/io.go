// SPDX-License-Identifier: AGPL-3.0-only
package bridge

import (
	"context"
	"io"
	"net"
	"net/netip"
	"sync"
	"time"
)

type resource struct {
	node      *node
	conn      net.Conn
	packet    net.PacketConn
	listener  net.Listener
	udp       bool
	readGate  chan struct{}
	writeGate chan struct{}
	accepted  chan *resource
	tcpPeer   string
	done      chan struct{}
	once      sync.Once
	// 小缓冲读取需要先接住整个 UDP 包才能判断截断，临时空间由 readGate 独占。
	udpScratch []byte
	// 仅在 writeGate 内访问；FIN成功后拒绝后续写入并允许重复半关闭。
	writeClosed bool
}

func newResource(n *node) *resource {
	return &resource{node: n, readGate: make(chan struct{}, 1), writeGate: make(chan struct{}, 1), done: make(chan struct{})}
}
func (s *resource) Close() error {
	s.once.Do(func() {
		close(s.done)
		if s.conn != nil {
			_ = s.conn.Close()
		}
		if s.packet != nil {
			_ = s.packet.Close()
		}
		if s.listener != nil {
			_ = s.listener.Close()
		}
	})
	return nil
}
func (s *resource) localAddress() string {
	if s.conn != nil {
		return s.conn.LocalAddr().String()
	}
	if s.packet != nil {
		return s.packet.LocalAddr().String()
	}
	return s.listener.Addr().String()
}
func (r *Runtime) resource(id uint64) (*resource, error) {
	e, err := r.get(id)
	if err != nil {
		return nil, err
	}
	s, ok := e.value.(*resource)
	if !ok {
		return nil, fail("invalid_handle")
	}
	return s, nil
}
func (r *Runtime) register(n *node, s *resource, epoch uint64) (HandleResult, error) {
	r.mu.Lock()
	if n.closed.Load() || n.loggingOut || epoch != n.epoch {
		r.mu.Unlock()
		s.Close()
		return HandleResult{}, fail("closed")
	}
	if _, ok := r.entries[n.id]; !ok {
		r.mu.Unlock()
		s.Close()
		return HandleResult{}, fail("closed")
	}
	if len(r.entries) >= MaxHandles {
		r.mu.Unlock()
		s.Close()
		return HandleResult{}, fail("resource_limit")
	}
	r.next++
	id := r.next
	r.entries[id] = entry{n.id, s}
	r.mu.Unlock()
	return HandleResult{Handle: id, LocalAddress: s.localAddress()}, nil
}
func (n *node) ioEpoch() (uint64, error) {
	n.runtime.mu.Lock()
	defer n.runtime.mu.Unlock()
	if n.closed.Load() || n.loggingOut {
		return 0, fail("closed")
	}
	return n.epoch, nil
}
func (r *Runtime) dial(ctx context.Context, n *node, req Request) (HandleResult, error) {
	if (req.Network != "tcp" && req.Network != "udp") || req.Port == 0 {
		return HandleResult{}, fail("invalid_request")
	}
	epoch, err := n.ioEpoch()
	if err != nil {
		return HandleResult{}, err
	}
	ip, err := n.peer(ctx, req.PeerID, req.IP)
	if err != nil {
		return HandleResult{}, err
	}
	// 直接使用 tsnet 安装的官方 netstack 拨号函数。
	// Server.Dial 的通用路由在 peer 消失时允许系统拨号，这里必须始终关闭该退路。
	dialer := n.server.Sys().Dialer.Get()
	var conn net.Conn
	if req.Network == "udp" {
		conn, err = dialer.NetstackDialUDP(ctx, netip.AddrPortFrom(ip, req.Port))
	} else {
		conn, err = dialer.NetstackDialTCP(ctx, netip.AddrPortFrom(ip, req.Port))
	}
	if err != nil {
		return HandleResult{}, err
	}
	s := newResource(n)
	s.conn = conn
	s.udp = req.Network == "udp"
	if s.udp {
		if err = configureUDP(conn); err != nil {
			s.Close()
			return HandleResult{}, err
		}
	}
	if !s.udp {
		s.tcpPeer = netip.AddrPortFrom(ip, req.Port).String()
	}
	if err = ctx.Err(); err != nil {
		s.Close()
		return HandleResult{}, err
	}
	return r.register(n, s, epoch)
}
func (r *Runtime) listen(ctx context.Context, n *node, req Request) (HandleResult, error) {
	if req.Network != "tcp" && req.Network != "udp" {
		return HandleResult{}, fail("invalid_request")
	}
	epoch, err := n.ioEpoch()
	if err != nil {
		return HandleResult{}, err
	}
	st, err := n.snapshot(ctx)
	if err != nil {
		return HandleResult{}, err
	}
	if !st.LoggedIn {
		return HandleResult{}, fail("not_logged_in")
	}
	// 明确绑定本节点地址，禁止通过系统 socket 或任意接口伪装 Tailnet 监听。
	ip := req.IP
	if ip == "" && len(st.LocalAddresses) > 0 {
		ip = st.LocalAddresses[0]
	}
	valid := false
	for _, addr := range st.LocalAddresses {
		if addr == ip {
			valid = true
		}
	}
	if !valid {
		return HandleResult{}, fail("invalid_request")
	}
	addr := netip.AddrPortFrom(netip.MustParseAddr(ip), req.Port).String()
	s := newResource(n)
	s.udp = req.Network == "udp"
	if s.udp {
		s.packet, err = n.server.ListenPacket("udp", addr)
		if err == nil {
			err = configureUDP(s.packet)
			if err != nil {
				s.Close()
			}
		}
	} else {
		s.listener, err = n.server.Listen("tcp", addr)
	}
	if err != nil {
		return HandleResult{}, listenError(err, req.Network, netip.MustParseAddrPort(addr))
	}
	if err = ctx.Err(); err != nil {
		s.Close()
		return HandleResult{}, err
	}
	if s.listener != nil {
		s.accepted = make(chan *resource)
	}
	result, err := r.register(n, s, epoch)
	if err != nil {
		return HandleResult{}, err
	}
	if s.listener != nil {
		// 无缓冲交接最多持有一个待接收连接；超时不会遗留逐次 Accept goroutine。
		go func() {
			defer close(s.accepted)
			for {
				c, err := s.listener.Accept()
				if err != nil {
					return
				}
				// TCP 的对端地址在接入时固定；netstack 关闭后可能不再返回它。
				peer := c.RemoteAddr()
				if peer == nil {
					c.Close()
					continue
				}
				next := newResource(n)
				next.conn = c
				next.tcpPeer = peer.String()
				select {
				case s.accepted <- next:
				case <-s.done:
					next.Close()
					return
				}
			}
		}()
	}
	return result, nil
}
func (r *Runtime) accept(ctx context.Context, id uint64) (HandleResult, error) {
	s, err := r.resource(id)
	if err != nil {
		return HandleResult{}, err
	}
	if s.listener == nil {
		return HandleResult{}, fail("invalid_handle")
	}
	epoch, err := s.node.ioEpoch()
	if err != nil {
		return HandleResult{}, err
	}
	select {
	case <-ctx.Done():
		return HandleResult{}, ctx.Err()
	case <-s.done:
		return HandleResult{}, fail("closed")
	case next, ok := <-s.accepted:
		if !ok {
			return HandleResult{}, fail("closed")
		}
		// 连接已经从监听队列交接，轮询到期不能将其丢弃；调用方主动取消仍须关闭连接。
		if err := ctx.Err(); err == context.Canceled {
			next.Close()
			return HandleResult{}, err
		}
		return r.register(s.node, next, epoch)
	}
}
func acquire(ctx context.Context, s *resource, gate chan struct{}) error {
	select {
	case <-ctx.Done():
		return ctx.Err()
	case <-s.done:
		return fail("closed")
	case gate <- struct{}{}:
	}
	select {
	case <-s.done:
		<-gate
		return fail("closed")
	default:
	}
	if err := ctx.Err(); err != nil {
		<-gate
		return err
	}
	return nil
}
func deadline(ctx context.Context, set func(time.Time) error) func() {
	d, _ := ctx.Deadline()
	_ = set(d)
	done := make(chan struct{})
	stop := context.AfterFunc(ctx, func() { _ = set(time.Now()); close(done) })
	return func() {
		if !stop() {
			<-done
		}
		_ = set(time.Time{})
	}
}

// Read 在返回前完整读取一个 UDP 包。目标缓冲太小时显式报错并丢弃整包，绝不静默截断。
func (r *Runtime) Read(id uint64, buf []byte, ms int, cancelID uint64) (count int, from string, err error) {
	if len(buf) < 1 || len(buf) > MaxIO {
		return 0, "", fail("invalid_request")
	}
	s, err := r.resource(id)
	if err != nil {
		return 0, "", err
	}
	if s.conn == nil && s.packet == nil {
		return 0, "", fail("invalid_handle")
	}
	ctx, cancel, err := r.context(Request{TimeoutMS: ms, CancelID: cancelID})
	if err != nil {
		return 0, "", err
	}
	defer cancel()
	if err = acquire(ctx, s, s.readGate); err != nil {
		return 0, "", err
	}
	defer func() { <-s.readGate }()
	set := s.connReadDeadline()
	restore := deadline(ctx, set)
	defer restore()
	target := buf
	buffered := s.udp && len(buf) < MaxIO
	if buffered {
		if s.udpScratch == nil {
			s.udpScratch = make([]byte, MaxIO)
		}
		target = s.udpScratch
	}
	var addr net.Addr
	if s.packet != nil {
		count, addr, err = s.packet.ReadFrom(target)
	} else {
		count, err = s.conn.Read(target)
		if s.udp {
			addr = s.conn.RemoteAddr()
		} else {
			from = s.tcpPeer
		}
	}
	if ctx.Err() != nil && count == 0 {
		err = ctx.Err()
	}
	if buffered {
		if count > len(buf) {
			return 0, "", fail("buffer_too_small")
		}
		copy(buf, target[:count])
	}
	if addr != nil {
		from = addr.String()
	}
	if err == io.EOF {
		return count, from, nil
	}
	return
}
func (s *resource) connReadDeadline() func(time.Time) error {
	if s.packet != nil {
		return s.packet.SetReadDeadline
	}
	return s.conn.SetReadDeadline
}
func (s *resource) connWriteDeadline() func(time.Time) error {
	if s.packet != nil {
		return s.packet.SetWriteDeadline
	}
	return s.conn.SetWriteDeadline
}

// Write 的 TCP 返回值可能小于输入长度；UDP 每次只发送一个完整数据报。
func (r *Runtime) Write(id uint64, data []byte, to string, ms int, cancelID uint64) (count int, err error) {
	if len(data) > MaxIO {
		return 0, fail("invalid_request")
	}
	s, err := r.resource(id)
	if err != nil {
		return 0, err
	}
	if s.conn == nil && s.packet == nil {
		return 0, fail("invalid_handle")
	}
	if s.udp && len(data) > MaxDatagram {
		return 0, fail("packet_too_large")
	}
	ctx, cancel, err := r.context(Request{TimeoutMS: ms, CancelID: cancelID})
	if err != nil {
		return 0, err
	}
	defer cancel()
	if err = acquire(ctx, s, s.writeGate); err != nil {
		return 0, err
	}
	defer func() { <-s.writeGate }()
	if s.writeClosed {
		return 0, fail("write_closed")
	}
	restore := deadline(ctx, s.connWriteDeadline())
	defer restore()
	if s.packet != nil {
		ap, e := netip.ParseAddrPort(to)
		if e != nil || ap.Port() == 0 {
			return 0, fail("invalid_request")
		}
		// PacketConn 由官方 netstack 创建，WriteTo 不可能回退到系统 socket。
		// 权限与目的路由由官方 netmap/ACL/WireGuard 处理，避免逐包调用控制 API。
		count, err = s.packet.WriteTo(data, net.UDPAddrFromAddrPort(ap))
	} else {
		if to != "" {
			return 0, fail("invalid_request")
		}
		count, err = s.conn.Write(data)
	}
	if ctx.Err() != nil && count == 0 {
		err = ctx.Err()
	}
	if s.udp && err == nil && count != len(data) {
		err = io.ErrShortWrite
	}
	return
}
