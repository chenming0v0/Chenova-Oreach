// SPDX-License-Identifier: AGPL-3.0-only
package bridge

import (
	"context"
	"encoding/binary"
	"io"
	"net"
	"net/netip"
	"sync"

	"github.com/tailscale/tailcat"
	"tailscale.com/tailcfg"
	"tailscale.com/types/key"
	"tailscale.com/types/logger"
)

const assistPort = 42921
const maxQUICPacket = 2048

// 只连接本次 Ornova QUIC 套接字。WireGuard 身份、监听和对端均随句柄释放。
type assistLink struct {
	mu          sync.Mutex
	closed      bool
	local       *net.UDPConn
	target      netip.AddrPort
	client      *tailcat.Client
	server      *tailcat.Server
	udp, stream net.Conn
}

func (a *assistLink) bind(port uint16) error {
	if port == 0 {
		return fail("invalid_request")
	}
	local, err := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	if err != nil {
		return err
	}
	a.mu.Lock()
	defer a.mu.Unlock()
	if a.closed || a.local != nil {
		local.Close()
		return fail("closed")
	}
	a.local = local
	a.target = netip.AddrPortFrom(netip.AddrFrom4([4]byte{127, 0, 0, 1}), port)
	go a.outgoing(local, a.target)
	return nil
}

func (a *assistLink) Close() error {
	a.mu.Lock()
	if a.closed {
		a.mu.Unlock()
		return nil
	}
	a.closed = true
	local, udp, stream, server, client := a.local, a.udp, a.stream, a.server, a.client
	a.mu.Unlock()
	if local != nil {
		local.Close()
	}
	if udp != nil {
		udp.Close()
	}
	if stream != nil {
		stream.Close()
	}
	if server != nil {
		server.Close()
	}
	if client != nil {
		client.Close()
	}
	return nil
}

func (a *assistLink) incoming(conn net.Conn, stream bool) {
	a.mu.Lock()
	slot := &a.udp
	if stream {
		slot = &a.stream
	}
	if a.closed || *slot != nil {
		a.mu.Unlock()
		conn.Close()
		return
	}
	*slot = conn
	local, target := a.local, a.target
	a.mu.Unlock()
	defer func() {
		a.mu.Lock()
		if *slot == conn {
			*slot = nil
		}
		a.mu.Unlock()
		conn.Close()
	}()
	var data [maxQUICPacket + 1]byte
	for {
		var n int
		var err error
		if stream {
			var header [2]byte
			if _, err = io.ReadFull(conn, header[:]); err != nil {
				return
			}
			n = int(binary.BigEndian.Uint16(header[:]))
			if n <= tailcat.MaxUDPPayload || n > maxQUICPacket {
				return
			}
			_, err = io.ReadFull(conn, data[:n])
		} else {
			n, err = conn.Read(data[:])
			if n > tailcat.MaxUDPPayload {
				return
			}
		}
		if err != nil {
			return
		}
		if n == 0 {
			continue
		}
		if _, err = local.WriteToUDPAddrPort(data[:n], target); err != nil {
			return
		}
	}
}

func (a *assistLink) outgoing(local *net.UDPConn, target netip.AddrPort) {
	var frame [maxQUICPacket + 3]byte
	for {
		n, from, err := local.ReadFromUDPAddrPort(frame[2:])
		if err != nil {
			return
		}
		if from != target || n == 0 || n > maxQUICPacket {
			continue
		}
		a.mu.Lock()
		udp, stream := a.udp, a.stream
		a.mu.Unlock()
		if n <= tailcat.MaxUDPPayload {
			if udp != nil {
				if _, err = udp.Write(frame[2 : 2+n]); err != nil {
					return
				}
			}
			continue
		}
		// 大于无分片 UDP 上限的 QUIC 包按长度经同一隧道的 TCP 流传递。
		if stream != nil {
			binary.BigEndian.PutUint16(frame[:2], uint16(n))
			if _, err = stream.Write(frame[:n+2]); err != nil {
				return
			}
		}
	}
}

type assistResult struct {
	Handle    uint64 `json:"handle"`
	PublicKey string `json:"public_key,omitempty"`
	Address   string `json:"address,omitempty"`
	Port      uint16 `json:"port,omitempty"`
}

func (r *Runtime) assist(ctx context.Context, req Request) (any, error) {
	switch req.Op {
	case "assist_key":
		c := &tailcat.Client{Logf: logger.Discard, Key: key.NewNode()}
		id, err := r.add(0, &assistLink{client: c})
		if err != nil {
			return nil, err
		}
		return assistResult{Handle: id, PublicKey: c.PublicKey().String()}, nil
	case "assist_listen":
		return r.listenAssist(ctx, req, nil)
	default:
		e, err := r.get(req.Handle)
		if err != nil {
			return nil, err
		}
		a, ok := e.value.(*assistLink)
		if !ok || a.client == nil {
			return nil, fail("invalid_handle")
		}
		addr := tailcat.Addr(req.Address)
		if _, err = tailcat.ParseAddr(addr); err != nil {
			return nil, fail("invalid_request")
		}
		if err = a.bind(req.Port); err != nil {
			return nil, err
		}
		c := a.client
		c.Server = addr
		stream, err := c.DialTCPPort(ctx, assistPort)
		if err != nil {
			return nil, err
		}
		udp, err := c.DialUDPPort(ctx, assistPort)
		if err != nil {
			stream.Close()
			return nil, err
		}
		go a.incoming(stream, true)
		go a.incoming(udp, false)
		return assistResult{Handle: req.Handle, Port: a.local.LocalAddr().(*net.UDPAddr).AddrPort().Port()}, nil
	}
}

func (r *Runtime) listenAssist(ctx context.Context, req Request, region *tailcfg.DERPRegion) (any, error) {
	var peer key.NodePublic
	if err := peer.UnmarshalText([]byte(req.PeerID)); err != nil || peer.IsZero() {
		return nil, fail("invalid_request")
	}
	a := &assistLink{}
	if err := a.bind(req.Port); err != nil {
		return nil, err
	}
	s := &tailcat.Server{Region: region, Logf: logger.Discard, AllowClient: func(k key.NodePublic) bool { return k == peer }}
	s.OnUDP = func(port uint16) func(tailcat.ConnPacketConn) {
		if port != assistPort {
			return nil
		}
		return func(conn tailcat.ConnPacketConn) { a.incoming(conn, false) }
	}
	s.OnTCP = func(port uint16) func(net.Conn) {
		if port != assistPort {
			return nil
		}
		return func(conn net.Conn) { a.incoming(conn, true) }
	}
	a.server = s
	if err := s.StartContext(ctx); err != nil {
		a.Close()
		return nil, err
	}
	id, err := r.add(0, a)
	if err != nil {
		a.Close()
		return nil, err
	}
	return assistResult{Handle: id, Address: string(s.TailcatAddr()), Port: a.local.LocalAddr().(*net.UDPAddr).AddrPort().Port()}, nil
}
