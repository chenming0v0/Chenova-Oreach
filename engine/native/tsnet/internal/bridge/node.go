// SPDX-License-Identifier: AGPL-3.0-only
package bridge

import (
	"context"
	"net/netip"
	"net/url"
	"os"
	"path/filepath"
	"runtime"
	"sort"
	"sync"
	"sync/atomic"
	"time"

	"tailscale.com/client/local"
	"tailscale.com/envknob"
	"tailscale.com/ipn"
	"tailscale.com/ipn/ipnstate"
	"tailscale.com/tailcfg"
	"tailscale.com/tsnet"
	"tailscale.com/types/logger"
)

type node struct {
	id                  uint64
	epoch               uint64
	loggingOut          bool
	reconfigure         bool
	runtime             *Runtime
	server              *tsnet.Server
	client              *local.Client
	ctx                 context.Context
	cancel              context.CancelFunc
	ready               chan struct{}
	stopped             chan struct{}
	startOnce           sync.Once
	stopOnce            sync.Once
	closed              atomic.Bool
	startErr            error
	stopErr             error
	dir                 string
	hasHostnameOverride bool
	authGate            chan struct{}
	measureMu           sync.Mutex
	measurements        map[string]Measurement
}

func (r *Runtime) create(cfg Config) (HandleResult, error) {
	// 环境变量凭据会绕过本应用显式登录，禁止其污染身份选择。
	for _, name := range []string{"TS_AUTHKEY", "TS_AUTH_KEY", "TS_CLIENT_SECRET", "TS_CLIENT_ID", "TS_ID_TOKEN", "TS_AUDIENCE", "TSNET_FORCE_LOGIN"} {
		if os.Getenv(name) != "" {
			return HandleResult{}, fail("environment_auth")
		}
	}
	envknob.SetNoLogsNoSupport()
	if cfg.ControlURL == "" {
		cfg.ControlURL = "https://controlplane.tailscale.com"
	}
	if !filepath.IsAbs(cfg.StateDir) || cfg.Hostname == "" {
		return HandleResult{}, fail("invalid_request")
	}
	cfg.Hostname = oreachHostname(cfg.Hostname)
	if !validHostname(cfg.Hostname) {
		return HandleResult{}, fail("invalid_request")
	}
	if cfg.ControlURL != "" {
		u, err := url.Parse(cfg.ControlURL)
		if err != nil || u.Host == "" || u.User != nil || u.RawQuery != "" || u.Fragment != "" {
			return HandleResult{}, fail("invalid_request")
		}
		// 明文地址只允许进程内 CI 的环回控制服务；实际部署使用 HTTPS。
		ip, _ := netip.ParseAddr(u.Hostname())
		if u.Scheme != "https" && !(u.Scheme == "http" && ip.IsLoopback()) {
			return HandleResult{}, fail("invalid_request")
		}
	}
	if err := os.MkdirAll(cfg.StateDir, 0700); err != nil {
		return HandleResult{}, fail("io")
	}
	dir, err := filepath.EvalSymlinks(cfg.StateDir)
	if err != nil {
		return HandleResult{}, fail("io")
	}
	info, err := os.Stat(dir)
	if err != nil || !info.IsDir() {
		return HandleResult{}, fail("invalid_request")
	}
	if err = os.Chmod(dir, 0700); err != nil {
		return HandleResult{}, fail("io")
	}
	dir = dirKey(dir)
	hasHostnameOverride := false
	if hostname, ok, err := readHostnameOverride(dir); err != nil {
		return HandleResult{}, err
	} else if ok {
		hasHostnameOverride = true
		cfg.Hostname = oreachHostname(hostname)
		if !validHostname(cfg.Hostname) {
			return HandleResult{}, fail("invalid_request")
		}
		if cfg.Hostname != hostname {
			if err := writeHostnameOverride(dir, cfg.Hostname); err != nil {
				return HandleResult{}, fail("io")
			}
		}
	}
	if runtime.GOOS == "android" {
		if err := configureAndroidLogDir(dir); err != nil {
			return HandleResult{}, fail("io")
		}
	}
	r.mu.Lock()
	if r.dirs[dir] {
		r.mu.Unlock()
		return HandleResult{}, fail("busy")
	}
	r.dirs[dir] = true
	r.mu.Unlock()
	ctx, cancel := context.WithCancel(context.Background())
	n := &node{runtime: r, ctx: ctx, cancel: cancel, ready: make(chan struct{}), stopped: make(chan struct{}), dir: dir,
		hasHostnameOverride: hasHostnameOverride,
		authGate:            make(chan struct{}, 1), measurements: make(map[string]Measurement),
		server: &tsnet.Server{Dir: dir, Hostname: cfg.Hostname, ControlURL: cfg.ControlURL,
			Logf: logger.Discard, UserLogf: logger.Discard}}
	id, err := r.add(0, n)
	if err != nil {
		cancel()
		r.mu.Lock()
		delete(r.dirs, dir)
		r.mu.Unlock()
		return HandleResult{}, err
	}
	n.id = id
	return HandleResult{Handle: id}, nil
}

func (n *node) context(parent context.Context) (context.Context, context.CancelFunc) {
	ctx, cancel := context.WithCancel(parent)
	stop := context.AfterFunc(n.ctx, cancel)
	return ctx, func() { stop(); cancel() }
}
func (n *node) start(ctx context.Context) error {
	if err := platformReady(); err != nil {
		return err
	}
	if n.closed.Load() {
		return fail("closed")
	}
	n.startOnce.Do(func() {
		go func() {
			err := n.server.Start()
			if err == nil {
				n.client, err = n.server.LocalClient()
			}
			if err == nil {
				mctx, mcancel := context.WithTimeout(n.ctx, 5*time.Second)
				n.migrateLegacyHostname(mctx)
				mcancel()
			}
			if err != nil {
				n.startErr = fail("start_failed")
			}
			close(n.ready)
		}()
	})
	select {
	case <-ctx.Done():
		return ctx.Err()
	case <-n.ready:
		if n.closed.Load() {
			return fail("closed")
		}
		return n.startErr
	}
}
func (n *node) migrateLegacyHostname(parent context.Context) {
	if n.hasHostnameOverride || isLegacyWindowsHostname(n.server.Hostname) {
		return
	}
	ctx, cancel := n.context(parent)
	defer cancel()
	select {
	case n.authGate <- struct{}{}:
		defer func() { <-n.authGate }()
	case <-ctx.Done():
		return
	}
	if n.client == nil || n.closed.Load() {
		return
	}
	prefs, err := n.client.GetPrefs(ctx)
	if err != nil || prefs == nil || !isLegacyWindowsHostname(prefs.Hostname) {
		return
	}
	// 自动迁移仅更新 prefs 与控制面主机名，不写入 oreach-hostname，避免固化旧机器名。
	if updated, err := n.client.EditPrefs(ctx, &ipn.MaskedPrefs{
		Prefs:       ipn.Prefs{Hostname: n.server.Hostname},
		HostnameSet: true,
	}); err == nil && updated != nil && updated.Hostname != "" {
		n.server.Hostname = updated.Hostname
	}
}
func (n *node) stop() {
	n.stopOnce.Do(func() {
		n.closed.Store(true)
		n.cancel()
		n.runtime.closeOwned(n.id)
		// 官方禁止 Close 与 Start 并发。尚未启动的实例只释放占用。
		neverStarted := false
		n.startOnce.Do(func() { neverStarted = true; n.startErr = fail("closed"); close(n.ready) })
		go func() {
			<-n.ready
			if !neverStarted {
				if err := n.server.Close(); err != nil {
					n.stopErr = publicError(err)
				}
			}
			n.runtime.mu.Lock()
			delete(n.runtime.dirs, n.dir)
			n.runtime.mu.Unlock()
			close(n.stopped)
		}()
	})
}
func (n *node) status(ctx context.Context) (*ipnstate.Status, error) { return n.client.Status(ctx) }
func (n *node) snapshot(ctx context.Context) (Snapshot, error) {
	st, err := n.status(ctx)
	if err != nil {
		return Snapshot{}, err
	}
	out := emptySnapshot()
	out.BackendState = st.BackendState
	out.LoginRequired = st.BackendState == "NeedsLogin" || (st.BackendState == "Stopped" && !st.HaveNodeKey) || (st.Self != nil && st.Self.Expired)
	out.LoginURL = st.AuthURL
	out.LoggedIn = st.BackendState == "Running" && st.Self != nil && len(st.TailscaleIPs) > 0 && !st.Self.Expired
	if out.LoggedIn {
		out.LoginURL = ""
		out.Self = &LocalNode{ID: string(st.Self.ID), Name: st.Self.HostName, OS: st.Self.OS}
		user := st.User[st.Self.UserID]
		out.DisplayName = user.DisplayName
		if out.DisplayName == "" {
			out.DisplayName = user.LoginName
		}
	}
	for _, ip := range st.TailscaleIPs {
		out.LocalAddresses = append(out.LocalAddresses, ip.String())
	}
	n.measureMu.Lock()
	defer n.measureMu.Unlock()
	live := make(map[string]bool)
	for _, p := range st.Peer {
		if !isOreachHostname(p.HostName) {
			continue
		}
		id := string(p.ID)
		live[id] = true
		m, ok := n.measurements[id]
		if !ok {
			m = newMeasurement()
		}
		if m.MeasuredAt != nil && time.Now().UnixMilli()-*m.MeasuredAt > 30000 {
			m.MeasurementState = "stale"
		}
		// 同账号只按控制面用户 ID 判定。
		sameAccount := out.LoggedIn && st.Self.UserID != 0 && p.UserID == st.Self.UserID &&
			!p.Expired && p.AltSharerUserID == 0
		peer := Peer{ID: id, Name: p.HostName, OS: p.OS, Online: p.Online, SameAccount: sameAccount, Addresses: []string{}, Measurement: m}
		for _, ip := range p.TailscaleIPs {
			peer.Addresses = append(peer.Addresses, ip.String())
		}
		out.Peers = append(out.Peers, peer)
	}
	for id := range n.measurements {
		if !live[id] {
			delete(n.measurements, id)
		}
	}
	sort.Slice(out.Peers, func(i, j int) bool { return out.Peers[i].ID < out.Peers[j].ID })
	return out, nil
}
func (n *node) rename(ctx context.Context, hostname string) (Snapshot, error) {
	hostname = oreachHostname(hostname)
	if !validHostname(hostname) {
		return Snapshot{}, fail("invalid_request")
	}
	select {
	case n.authGate <- struct{}{}:
		defer func() { <-n.authGate }()
	case <-ctx.Done():
		return Snapshot{}, ctx.Err()
	}
	st, err := n.status(ctx)
	if err != nil {
		return Snapshot{}, err
	}
	if st.BackendState != "Running" || st.Self == nil || st.Self.Expired {
		return Snapshot{}, fail("not_logged_in")
	}
	previousOverride, hadOverride, err := readHostnameOverride(n.dir)
	if err != nil {
		return Snapshot{}, err
	}
	if err := writeHostnameOverride(n.dir, hostname); err != nil {
		return Snapshot{}, fail("io")
	}
	prefs, err := n.client.EditPrefs(ctx, &ipn.MaskedPrefs{
		Prefs:       ipn.Prefs{Hostname: hostname},
		HostnameSet: true,
	})
	if err != nil {
		if restoreErr := restoreHostnameOverride(n.dir, previousOverride, hadOverride); restoreErr != nil {
			return Snapshot{}, fail("io")
		}
		if ctx.Err() != nil {
			return Snapshot{}, ctx.Err()
		}
		return Snapshot{}, fail("auth_failed")
	}
	// 注销后重新登录时沿用已保存的主机名。
	n.server.Hostname = prefs.Hostname
	snapshot, err := n.snapshot(ctx)
	if err != nil {
		return Snapshot{}, err
	}
	if snapshot.Self != nil {
		snapshot.Self.Name = prefs.Hostname
	}
	return snapshot, nil
}

func (n *node) auth(ctx context.Context, op, key string) (Snapshot, error) {
	select {
	case n.authGate <- struct{}{}:
		defer func() { <-n.authGate }()
	case <-ctx.Done():
		return Snapshot{}, ctx.Err()
	}
	var err error
	switch op {
	case "login_auth_key":
		if key == "" || len(key) > 4096 {
			return Snapshot{}, fail("invalid_request")
		}
		st, e := n.snapshot(ctx)
		if e != nil {
			return Snapshot{}, e
		}
		if st.LoggedIn {
			return st, nil
		}
		prefs := ipn.NewPrefs()
		prefs.ControlURL = n.server.ControlURL
		prefs.Hostname = n.server.Hostname
		prefs.WantRunning = true
		err = n.client.Start(ctx, ipn.Options{AuthKey: key, UpdatePrefs: prefs})
		// 与官方 CLI up 一致：Start 设置凭据后仍须触发登录状态机。
		if err == nil {
			err = n.client.StartLoginInteractive(ctx)
		}
	case "login_interactive":
		st, e := n.snapshot(ctx)
		if e != nil {
			return Snapshot{}, e
		}
		if st.LoggedIn || st.LoginURL != "" {
			return st, nil
		}
		// 首次 Start 已触发官方登录；不重启该控制客户端以免生成多余身份。
		// Logout 删除官方 profile 后，重新登录才需要恢复指定控制地址和运行偏好。
		if n.reconfigure {
			prefs := ipn.NewPrefs()
			prefs.ControlURL = n.server.ControlURL
			prefs.Hostname = n.server.Hostname
			prefs.WantRunning = true
			err = n.client.Start(ctx, ipn.Options{UpdatePrefs: prefs})
		}
		if err == nil {
			err = n.client.StartLoginInteractive(ctx)
		}
	case "logout":
		n.reconfigure = true
		n.runtime.mu.Lock()
		n.loggingOut = true
		n.epoch++
		n.runtime.mu.Unlock()
		defer func() { n.runtime.mu.Lock(); n.loggingOut = false; n.runtime.mu.Unlock() }()
		// 注销一开始即使所有已选线路失效，及时唤醒读写和 accept。
		n.runtime.closeOwned(n.id)
		n.measureMu.Lock()
		clear(n.measurements)
		n.measureMu.Unlock()
		err = n.client.Logout(ctx)
	}
	if err != nil {
		if ctx.Err() != nil {
			return Snapshot{}, ctx.Err()
		}
		return Snapshot{}, fail("auth_failed")
	}
	tick := time.NewTicker(50 * time.Millisecond)
	defer tick.Stop()
	for {
		st, err := n.snapshot(ctx)
		if err != nil {
			return Snapshot{}, err
		}
		if op == "logout" {
			raw, e := n.status(ctx)
			if e != nil {
				return Snapshot{}, e
			}
			if !raw.HaveNodeKey && !st.LoggedIn {
				return st, nil
			}
		} else if st.LoggedIn || (op == "login_interactive" && st.LoginURL != "") {
			return st, nil
		}
		select {
		case <-ctx.Done():
			return Snapshot{}, ctx.Err()
		case <-tick.C:
		}
	}
}
func (n *node) peer(ctx context.Context, id, preferredIP string) (netip.Addr, error) {
	st, err := n.status(ctx)
	if err != nil {
		return netip.Addr{}, err
	}
	if st.BackendState != "Running" || st.Self == nil || st.Self.Expired {
		return netip.Addr{}, fail("not_logged_in")
	}
	for _, p := range st.Peer {
		if string(p.ID) == id && id != "" {
			if !isOreachHostname(p.HostName) {
				continue
			}
			for _, ip := range p.TailscaleIPs {
				if preferredIP == "" || ip.String() == preferredIP {
					return ip, nil
				}
			}
		}
	}
	return netip.Addr{}, fail("peer_unavailable")
}
func (n *node) ping(ctx context.Context, id, preferredIP string) (Measurement, error) {
	ip, err := n.peer(ctx, id, preferredIP)
	if err != nil {
		return Measurement{}, err
	}
	epoch, err := n.ioEpoch()
	if err != nil {
		return Measurement{}, err
	}
	result, err := n.client.Ping(ctx, ip, tailcfg.PingDisco)
	now := time.Now().UnixMilli()
	m := newMeasurement()
	m.MeasuredAt = &now
	m.TargetIP = ip.String()
	m.MeasurementState = "unreachable"
	if err == nil && result.Err == "" {
		ms := result.LatencySeconds * 1000
		m.RTTMS = &ms
		m.MeasurementState = "ok"
		switch {
		case result.PeerRelay != "":
			m.Path = "peer_relay"
		case result.Endpoint != "":
			m.Path = "direct"
		case result.DERPRegionID != 0:
			m.Path = "derp"
			m.DERPRegion = result.DERPRegionCode
		}
	} else if err == nil {
		err = fail("peer_unavailable")
	}
	n.runtime.mu.Lock()
	if n.epoch == epoch && !n.loggingOut && !n.closed.Load() {
		n.measureMu.Lock()
		n.measurements[id] = m
		n.measureMu.Unlock()
	}
	n.runtime.mu.Unlock()
	return m, err
}
