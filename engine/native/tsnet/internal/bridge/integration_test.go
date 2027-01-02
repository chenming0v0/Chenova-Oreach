// SPDX-License-Identifier: AGPL-3.0-only
package bridge

import (
	"bytes"
	"context"
	"errors"
	"net"
	"net/http/httptest"
	"net/netip"
	"path/filepath"
	"runtime"
	"testing"
	"time"

	"tailscale.com/net/netns"
	"tailscale.com/tailcfg"
	"tailscale.com/tstest/integration"
	"tailscale.com/tstest/integration/testcontrol"
	"tailscale.com/types/logger"
)

func control(t *testing.T, interactive bool, key string) *testcontrol.Server {
	t.Helper()
	netns.SetEnabled(false)
	t.Cleanup(func() { netns.SetEnabled(true) })
	c := &testcontrol.Server{DERPMap: integration.RunDERPAndSTUN(t, logger.Discard, "127.0.0.1"),
		RequireAuth: interactive, RequireAuthKey: key, AllOnline: true, AllNodesSameUser: true,
		DNSConfig: &tailcfg.DNSConfig{Proxied: true}, MagicDNSDomain: "ci.ts.net", Logf: logger.Discard}
	c.HTTPTestServer = httptest.NewUnstartedServer(c)
	c.HTTPTestServer.Start()
	t.Cleanup(c.HTTPTestServer.Close)
	return c
}
func invoke[T any](t *testing.T, r *Runtime, req Request) T {
	t.Helper()
	out, err := r.Call(req)
	if err != nil {
		t.Fatalf("%s: %s", req.Op, publicError(err).Code)
	}
	v, ok := out.(T)
	if !ok {
		t.Fatalf("%s unexpected type %T", req.Op, out)
	}
	return v
}
func makeNode(t *testing.T, r *Runtime, dir, name, url string) uint64 {
	t.Helper()
	value := invoke[HandleResult](t, r, Request{Op: "create", Config: &Config{dir, name, url}})
	t.Cleanup(func() {
		if n, e := r.getNode(value.Handle); e == nil {
			r.Close(value.Handle)
			select {
			case <-n.stopped:
			case <-time.After(10 * time.Second):
				t.Error("节点清理超时")
			}
		}
	})
	return value.Handle
}
func poll(t *testing.T, r *Runtime, id uint64, predicate func(Snapshot) bool) Snapshot {
	t.Helper()
	until := time.Now().Add(30 * time.Second)
	for time.Now().Before(until) {
		s := invoke[Snapshot](t, r, Request{Op: "snapshot", Handle: id, TimeoutMS: 1000})
		if predicate(s) {
			return s
		}
		time.Sleep(50 * time.Millisecond)
	}
	t.Fatal("等待官方状态超时")
	return Snapshot{}
}
func login(t *testing.T, r *Runtime, c *testcontrol.Server, id uint64) Snapshot {
	t.Helper()
	s := invoke[Snapshot](t, r, Request{Op: "login_interactive", Handle: id, TimeoutMS: 10000})
	if s.LoggedIn || s.LoginURL == "" {
		t.Fatal("未授权前不能登录成功")
	}
	if !c.CompleteAuth(s.LoginURL) {
		t.Fatal("控制服务未接受授权 URL")
	}
	return poll(t, r, id, func(s Snapshot) bool { return s.LoggedIn })
}
func TestOfficialControlTCPUDPIdentity(t *testing.T) {
	c := control(t, true, "")
	r := NewRuntime()
	root := t.TempDir()
	a := makeNode(t, r, filepath.Join(root, "a"), "ci-a", c.HTTPTestServer.URL)
	b := makeNode(t, r, filepath.Join(root, "b"), "ci-b", c.HTTPTestServer.URL)
	personal := makeNode(t, r, filepath.Join(root, "personal"), "ci-personal", c.HTTPTestServer.URL)
	personalNode, _ := r.getNode(personal)
	personalNode.server.Hostname = "ci-personal"
	sa := login(t, r, c, a)
	sb := login(t, r, c, b)
	sp := login(t, r, c, personal)
	if sa.DisplayName == "" || sb.DisplayName == "" {
		t.Fatal("实际身份显示名为空")
	}
	invoke[Snapshot](t, r, Request{Op: "start", Handle: a})
	// testcontrol 会保留历史注册节点，按当前实例地址选中目标而不是依赖 peer 数量。
	var peer Peer
	sa = poll(t, r, a, func(s Snapshot) bool {
		for _, p := range s.Peers {
			for _, ip := range p.Addresses {
				if ip == sb.LocalAddresses[0] {
					peer = p
					return true
				}
			}
		}
		return false
	})
	if sa.Self == nil || sb.Self == nil || sa.Self.ID == sb.Self.ID || sb.Self.ID != peer.ID || sa.Self.Name != "ci-a-mofo" {
		t.Fatal("本机TS身份未与对端节点身份一致")
	}
	if sa.Self.OS != runtime.GOOS || sb.Self.OS != runtime.GOOS || peer.OS != runtime.GOOS {
		t.Fatalf("TS 节点系统标识缺失或错误: selfA=%q selfB=%q peer=%q want=%q", sa.Self.OS, sb.Self.OS, peer.OS, runtime.GOOS)
	}
	if !isOreachHostname(sa.Self.Name) || !isOreachHostname(sb.Self.Name) || !isOreachHostname(peer.Name) {
		t.Fatal("Oreach Tailscale 后缀未应用到本机或 peer 快照")
	}
	if !peer.SameAccount {
		t.Fatal("名称后缀影响了基于控制面用户 ID 的同账号判定")
	}
	if sp.Self == nil || isOreachHostname(sp.Self.Name) {
		t.Fatal("测试用个人节点意外获得 Oreach 后缀")
	}
	for _, p := range sa.Peers {
		if p.ID == sp.Self.ID {
			t.Fatal("没有后缀的 Tailscale 设备进入 peer 快照")
		}
	}
	localNode, _ := r.getNode(a)
	if _, err := localNode.peer(context.Background(), sp.Self.ID, ""); err == nil || publicError(err).Code != "peer_unavailable" {
		t.Fatal("没有后缀的 Tailscale 设备仍可作为连接目标")
	}
	renamed := invoke[Snapshot](t, r, Request{Op: "rename", Handle: a, Hostname: "renamed-a", TimeoutMS: 10000})
	if renamed.Self == nil || renamed.Self.Name != "renamed-a-mofo" {
		t.Fatal("Tailscale 本机名称未通过 LocalAPI 更新")
	}
	poll(t, r, b, func(s Snapshot) bool {
		for _, p := range s.Peers {
			for _, ip := range p.Addresses {
				if ip == sa.LocalAddresses[0] && p.Name == "renamed-a-mofo" {
					return true
				}
			}
		}
		return false
	})
	m := invoke[Measurement](t, r, Request{Op: "ping", Handle: a, PeerID: peer.ID, TimeoutMS: 10000})
	if m.RTTMS == nil || m.Path == "unknown" || m.TargetIP == "" || m.MeasuredAt == nil {
		t.Fatal("缺失真实 peer ping 证据")
	}
	// 过期 RTT 必须保留测量时间并标为 stale，不能继续显示实时数值。
	n, _ := r.getNode(a)
	old := time.Now().Add(-31 * time.Second).UnixMilli()
	n.measureMu.Lock()
	cached := n.measurements[peer.ID]
	cached.MeasuredAt = &old
	n.measurements[peer.ID] = cached
	n.measureMu.Unlock()
	stale := invoke[Snapshot](t, r, Request{Op: "snapshot", Handle: a})
	for _, p := range stale.Peers {
		if p.ID == peer.ID && p.MeasurementState != "stale" {
			t.Fatal("旧 RTT 未失效")
		}
	}
	for _, network := range []string{"tcp", "udp"} {
		t.Run(network, func(t *testing.T) {
			listener := invoke[HandleResult](t, r, Request{Op: "listen", Handle: b, Network: network, Port: 0})
			defer r.Close(listener.Handle)
			if network == "tcp" {
				_, e := r.Call(Request{Op: "accept", Handle: listener.Handle, TimeoutMS: 20})
				if e == nil || publicError(e).Code != "timeout" {
					t.Fatal("空监听 accept 超时失效")
				}
			}
			ap, err := netip.ParseAddrPort(listener.LocalAddress)
			if err != nil {
				t.Fatal(err)
			}
			dial := invoke[HandleResult](t, r, Request{Op: "dial", Handle: a, Network: network, PeerID: peer.ID, IP: ap.Addr().String(), Port: ap.Port(), TimeoutMS: 10000})
			defer r.Close(dial.Handle)
			target := listener.Handle
			if network == "tcp" {
				accepted := invoke[HandleResult](t, r, Request{Op: "accept", Handle: listener.Handle})
				target = accepted.Handle
				defer r.Close(target)
			}
			// 两种不同长度的 UDP 包逐个往返，验证边界及 read-from/write-to。
			payloads := [][]byte{[]byte("hello-tailnet"), bytes.Repeat([]byte{0, 1, 2, 255}, 300)}
			if network == "udp" {
				payloads = append(payloads, []byte{})
			}
			for _, payload := range payloads {
				if n, e := r.Write(dial.Handle, payload, "", 3000, 0); e != nil || n != len(payload) {
					t.Fatalf("write n=%d err=%v", n, e)
				}
				received, from := readMessage(t, r, target, len(payload), network)
				if !bytes.Equal(received, payload) {
					t.Fatal("接收内容不一致")
				}
				to := ""
				if network == "udp" {
					to = from
				}
				if n, e := r.Write(target, received, to, 3000, 0); e != nil || n != len(payload) {
					t.Fatalf("echo n=%d err=%v", n, e)
				}
				echoed, _ := readMessage(t, r, dial.Handle, len(payload), network)
				if !bytes.Equal(echoed, payload) {
					t.Fatal("回文内容不一致")
				}
			}
			if network == "tcp" {
				verifyHalfClose(t, r, dial.Handle, target)
			} else {
				for _, id := range []uint64{dial.Handle, target} {
					if err := r.ShutdownWrite(id, 1000, 0); err == nil || publicError(err).Code != "unsupported" {
						t.Fatalf("UDP半关闭必须明确拒绝: %v", err)
					}
				}
			}
			_, conflict := r.Call(Request{Op: "listen", Handle: b, Network: network, IP: ap.Addr().String(), Port: ap.Port()})
			if conflict == nil || publicError(conflict).Code != "address_in_use" {
				t.Fatalf("真实监听冲突分类错误: %v", conflict)
			}
			if network == "udp" {
				r.Write(dial.Handle, []byte("oversized"), "", 1000, 0)
				_, _, e := r.Read(target, make([]byte, 2), 1000, 0)
				if e == nil || publicError(e).Code != "buffer_too_small" {
					t.Fatal("UDP 截断未显式报告")
				}
				if _, e = r.Write(dial.Handle, make([]byte, MaxDatagram+1), "", 1000, 0); e == nil || publicError(e).Code != "packet_too_large" {
					t.Fatal("UDP 大包上限失效")
				}
			}
		})
	}
	// 持久目录复用必须等 stop 完成；重复 stop 是幂等的。
	invoke[Snapshot](t, r, Request{Op: "stop", Handle: a, TimeoutMS: 10000})
	invoke[Snapshot](t, r, Request{Op: "stop", Handle: a, TimeoutMS: 10000})
	r.Close(a)
	// 模拟 Beta 4 保存的不带后缀名称，升级时沿用名称并自动迁移。
	if err := writeHostnameOverride(filepath.Join(root, "a"), "renamed-a"); err != nil {
		t.Fatal(err)
	}
	again := makeNode(t, r, filepath.Join(root, "a"), "ci-a", c.HTTPTestServer.URL)
	resumed := poll(t, r, again, func(s Snapshot) bool { return s.LoggedIn })
	if resumed.LocalAddresses[0] != sa.LocalAddresses[0] {
		t.Fatal("持久身份未恢复")
	}
	if resumed.Self == nil || resumed.Self.Name != "renamed-a-mofo" {
		t.Fatal("重启后没有恢复已保存的 Tailscale 设备名")
	}
	if saved, exists, err := readHostnameOverride(filepath.Join(root, "a")); err != nil || !exists || saved != "renamed-a-mofo" {
		t.Fatal("旧版 Tailscale 设备名未持久迁移")
	}
	loggedOut := invoke[Snapshot](t, r, Request{Op: "logout", Handle: again, TimeoutMS: 10000})
	if loggedOut.LoggedIn {
		t.Fatal("注销仍显示已登录")
	}
	invoke[Snapshot](t, r, Request{Op: "stop", Handle: again, TimeoutMS: 10000})
	r.Close(again)
	restarted := makeNode(t, r, filepath.Join(root, "a"), "ci-a", c.HTTPTestServer.URL)
	pending := invoke[Snapshot](t, r, Request{Op: "login_interactive", Handle: restarted, TimeoutMS: 10000})
	if pending.LoggedIn || pending.LoginURL == "" {
		t.Fatal("注销后复用目录不得自动恢复授权")
	}
	if !c.CompleteAuth(pending.LoginURL) {
		t.Fatal("注销后重新授权失败")
	}
	relogged := poll(t, r, restarted, func(s Snapshot) bool { return s.LoggedIn })
	if relogged.Self == nil || relogged.Self.Name != "renamed-a-mofo" {
		t.Fatal("注销后重新登录没有恢复已保存的 Tailscale 设备名")
	}
}
func readMessage(t *testing.T, r *Runtime, id uint64, size int, network string) ([]byte, string) {
	t.Helper()
	var out []byte
	from := ""
	for {
		buf := make([]byte, MaxIO)
		n, source, err := r.Read(id, buf, 3000, 0)
		if err != nil {
			t.Fatal(publicError(err))
		}
		out = append(out, buf[:n]...)
		from = source
		if network == "udp" || len(out) >= size {
			return out, from
		}
		if n == 0 {
			t.Fatal("TCP 提前 EOF")
		}
	}
}
func TestAuthKeyAndRejectedKey(t *testing.T) {
	c := control(t, false, "ci-ephemeral-auth-key")
	r := NewRuntime()
	id := makeNode(t, r, t.TempDir(), "key-node", c.HTTPTestServer.URL)
	_, err := r.Call(Request{Op: "login_auth_key", Handle: id, AuthKey: "wrong-key", TimeoutMS: 300})
	if err == nil {
		t.Fatal("无效 key 不能返回登录成功")
	}
	s := invoke[Snapshot](t, r, Request{Op: "login_auth_key", Handle: id, AuthKey: "ci-ephemeral-auth-key", TimeoutMS: 15000})
	if !s.LoggedIn {
		t.Fatal("有效 key 未完成登录")
	}
	invoke[Snapshot](t, r, Request{Op: "logout", Handle: id, TimeoutMS: 10000})
	s = invoke[Snapshot](t, r, Request{Op: "login_auth_key", Handle: id, AuthKey: "ci-ephemeral-auth-key", TimeoutMS: 15000})
	if !s.LoggedIn {
		t.Fatal("同实例注销后 auth key 重新登录失败")
	}
}
func TestLifecycleCancellationAndOwnership(t *testing.T) {
	r := NewRuntime()
	id := makeNode(t, r, t.TempDir(), "lifecycle", "https://controlplane.tailscale.com")
	n, _ := r.getNode(id)
	// net.Pipe 仅验证封装自身的取消/资源回收，不替代上面的真实 tsnet 网络验收。
	left, right := net.Pipe()
	defer right.Close()
	s := newResource(n)
	s.conn = left
	h, err := r.register(n, s, 0)
	if err != nil {
		t.Fatal(err)
	}
	c := invoke[HandleResult](t, r, Request{Op: "cancel_new"})
	finished := make(chan error, 1)
	go func() { _, _, e := r.Read(h.Handle, make([]byte, 8), 5000, c.Handle); finished <- e }()
	invoke[struct{}](t, r, Request{Op: "cancel", Handle: c.Handle})
	select {
	case e := <-finished:
		if !errors.Is(e, context.Canceled) {
			t.Fatalf("取消结果 %v", e)
		}
	case <-time.After(time.Second):
		t.Fatal("取消没有唤醒读取")
	}
	r.Close(c.Handle)
	_, _, err = r.Read(h.Handle, make([]byte, 8), 20, 0)
	if err == nil || publicError(err).Code != "timeout" {
		t.Fatal("取消遗留 deadline 或超时失效")
	}
	go func() { _, _, e := r.Read(h.Handle, make([]byte, 8), 5000, 0); finished <- e }()
	invoke[Snapshot](t, r, Request{Op: "stop", Handle: id, TimeoutMS: 1000})
	select {
	case e := <-finished:
		if e == nil {
			t.Fatal("stop 未中断读取")
		}
	case <-time.After(time.Second):
		t.Fatal("stop 卡住读取")
	}
	r.Close(id)
	r.Close(id)
	r.mu.Lock()
	defer r.mu.Unlock()
	if len(r.entries) != 0 || len(r.dirs) != 0 {
		t.Fatal("句柄或目录占用泄漏")
	}
}
func TestJSONAndSecretRedaction(t *testing.T) {
	r := NewRuntime()
	for _, input := range []string{`{"op":"nope"}`, `{"op":"create","unknown":1}`, `{} {}`, `{"op":"create","config":{"state_dir":"relative","hostname":"x"}}`} {
		if bytes.Contains(r.JSON([]byte(input)), []byte(`"ok":true`)) {
			t.Fatal("无效请求通过")
		}
	}
	err := errors.New("tskey-auth-PRIVATE https://login.example/secret")
	if bytes.Contains(IOResponse(0, "", err), []byte("PRIVATE")) {
		t.Fatal("上游错误泄露凭据")
	}
}

func TestLateDialAndDuplicateDirectory(t *testing.T) {
	r := NewRuntime()
	dir := t.TempDir()
	id := makeNode(t, r, dir, "owner", "https://controlplane.tailscale.com")
	_, err := r.Call(Request{Op: "create", Config: &Config{dir, "duplicate", ""}})
	if err == nil || publicError(err).Code != "busy" {
		t.Fatal("同一目录不能并行持有两个身份实例")
	}
	n, _ := r.getNode(id)
	epoch, _ := n.ioEpoch()
	left, right := net.Pipe()
	defer right.Close()
	delayed := newResource(n)
	delayed.conn = left
	n.runtime.mu.Lock()
	n.epoch++
	n.runtime.mu.Unlock()
	_, err = r.register(n, delayed, epoch)
	if err == nil {
		t.Fatal("注销前的迟到拨号未被拒绝")
	}
	if _, e := right.Write([]byte("x")); e == nil {
		t.Fatal("被拒绝的迟到连接未回收")
	}
	invoke[Snapshot](t, r, Request{Op: "stop", Handle: id, TimeoutMS: 1000})
}

func TestLegacyWindowsHostnameAutoMigration(t *testing.T) {
	c := control(t, true, "")
	r := NewRuntime()
	dir := filepath.Join(t.TempDir(), "win")

	legacy := makeNode(t, r, dir, "oreach-windows", c.HTTPTestServer.URL)
	s0 := login(t, r, c, legacy)
	if s0.Self == nil || s0.Self.Name != "oreach-windows-mofo" {
		t.Fatalf("legacy self name = %+v, want oreach-windows-mofo", s0.Self)
	}
	invoke[Snapshot](t, r, Request{Op: "stop", Handle: legacy, TimeoutMS: 10000})
	r.Close(legacy)

	// 无 oreach-hostname 覆盖文件时，启动自动将 oreach-windows-mofo 迁移为新默认主机名，且不写入覆盖文件。
	upgraded := makeNode(t, r, dir, "oreach-HEI1491", c.HTTPTestServer.URL)
	s1 := poll(t, r, upgraded, func(s Snapshot) bool { return s.LoggedIn && s.Self != nil && s.Self.Name == "oreach-HEI1491-mofo" })
	if s1.Self == nil || s1.Self.Name != "oreach-HEI1491-mofo" {
		t.Fatalf("migrated self name = %+v, want oreach-HEI1491-mofo", s1.Self)
	}
	if _, exists, err := readHostnameOverride(dir); err != nil || exists {
		t.Fatalf("auto migration must not write override file: exists=%v err=%v", exists, err)
	}
	invoke[Snapshot](t, r, Request{Op: "stop", Handle: upgraded, TimeoutMS: 10000})
	r.Close(upgraded)

	// 用户显式写入 oreach-hostname 时，自动迁移必须尊重覆盖文件，不得改名。
	if err := writeHostnameOverride(dir, "oreach-windows-mofo"); err != nil {
		t.Fatal(err)
	}
	manual := makeNode(t, r, dir, "oreach-HEI1491", c.HTTPTestServer.URL)
	s2 := poll(t, r, manual, func(s Snapshot) bool { return s.LoggedIn })
	if s2.Self == nil || s2.Self.Name != "oreach-windows-mofo" {
		t.Fatalf("manual override self name = %+v, want oreach-windows-mofo", s2.Self)
	}
	invoke[Snapshot](t, r, Request{Op: "stop", Handle: manual, TimeoutMS: 10000})
	r.Close(manual)
}
