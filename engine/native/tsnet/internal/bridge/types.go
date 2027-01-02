// SPDX-License-Identifier: AGPL-3.0-only
package bridge

import (
	"context"
	"encoding/json"
	"errors"
	"net"
	"strings"
	"syscall"
	"time"

	"gvisor.dev/gvisor/pkg/tcpip"
)

const (
	MaxIO       = 65536
	MaxDatagram = 65507
	MaxJSON     = 1 << 20
	MaxHandles  = 4096
)

const oreachDeviceSuffix = "-mofo"

type Failure struct {
	Code    string `json:"code"`
	Message string `json:"message"`
}

func (e *Failure) Error() string { return e.Code }
func fail(code string) *Failure  { return &Failure{code, messages[code]} }

var messages = map[string]string{
	"environment_auth":        "检测到外部 Tailscale 认证环境变量，需由应用显式提供登录凭据",
	"network_not_initialized": "Android 网卡信息尚未初始化", "unsupported_platform": "此平台不支持该操作",
	"invalid_request": "请求参数无效", "invalid_handle": "句柄无效", "closed": "资源已关闭",
	"timeout": "操作超时", "canceled": "操作已取消", "io": "隧道操作失败",
	"not_logged_in": "Tailscale 尚未就绪", "peer_unavailable": "目标设备不存在或地址不匹配",
	"busy": "资源正在使用", "buffer_too_small": "缓冲区不足，当前数据报已丢弃",
	"packet_too_large": "数据报超过上限", "start_failed": "tsnet 启动失败", "auth_failed": "登录或注销失败",
	"resource_limit": "句柄数量达到上限",
	"unsupported":    "此资源不支持写方向半关闭", "write_closed": "TCP写方向已关闭",
	"address_in_use":     "监听地址与端口已被占用",
	"connection_refused": "无法连接对端 TS 远控服务",
}

func publicError(err error) *Failure {
	if err == nil {
		return nil
	}
	var f *Failure
	if errors.As(err, &f) {
		return f
	}
	if errors.Is(err, context.Canceled) {
		return fail("canceled")
	}
	if errors.Is(err, context.DeadlineExceeded) {
		return fail("timeout")
	}
	if errors.Is(err, net.ErrClosed) {
		return fail("closed")
	}
	var ne net.Error
	if errors.As(err, &ne) && ne.Timeout() {
		return fail("timeout")
	}
	if errors.Is(err, syscall.ECONNREFUSED) {
		return fail("connection_refused")
	}
	// gonet 将 TCP 的底层错误包装为 net.OpError，内部仅保留错误文本。
	var op *net.OpError
	if errors.As(err, &op) && op.Net == "tcp" && op.Err != nil {
		msg := op.Err.Error()
		if op.Op == "write" && msg == (&tcpip.ErrClosedForSend{}).String() {
			return fail("write_closed")
		}
		if op.Op == "dial" && (strings.Contains(strings.ToLower(msg), "connection refused") ||
			strings.Contains(msg, (&tcpip.ErrConnectionRefused{}).String())) {
			return fail("connection_refused")
		}
	}
	// 上游错误可能携带认证 URL 或用户路径，禁止原样跨 ABI 输出。
	return fail("io")
}

type Config struct {
	StateDir   string `json:"state_dir"`
	Hostname   string `json:"hostname"`
	ControlURL string `json:"control_url,omitempty"`
}
type Request struct {
	Address      string        `json:"address,omitempty"`
	NetworkState *NetworkState `json:"network_state,omitempty"`
	Op           string        `json:"op"`
	Handle       uint64        `json:"handle,omitempty"`
	CancelID     uint64        `json:"cancel_id,omitempty"`
	TimeoutMS    int           `json:"timeout_ms,omitempty"`
	Config       *Config       `json:"config,omitempty"`
	AuthKey      string        `json:"auth_key,omitempty"`
	Hostname     string        `json:"hostname,omitempty"`
	PeerID       string        `json:"peer_id,omitempty"`
	IP           string        `json:"ip,omitempty"`
	Port         uint16        `json:"port,omitempty"`
	Network      string        `json:"network,omitempty"`
}
type Response struct {
	OK     bool     `json:"ok"`
	Result any      `json:"result,omitempty"`
	Error  *Failure `json:"error,omitempty"`
}
type HandleResult struct {
	Handle       uint64 `json:"handle"`
	LocalAddress string `json:"local_address,omitempty"`
}
type LocalNode struct {
	ID   string `json:"id"`
	Name string `json:"name"`
	OS   string `json:"os,omitempty"`
}

type Snapshot struct {
	Self           *LocalNode `json:"self,omitempty"`
	LoggedIn       bool       `json:"logged_in"`
	LoginRequired  bool       `json:"login_required,omitempty"`
	DisplayName    string     `json:"display_name"`
	LoginURL       string     `json:"login_url"`
	BackendState   string     `json:"backend_state"`
	LocalAddresses []string   `json:"local_addresses"`
	Peers          []Peer     `json:"peers"`
}
type Peer struct {
	ID          string   `json:"id"`
	Name        string   `json:"name"`
	OS          string   `json:"os,omitempty"`
	Addresses   []string `json:"addresses"`
	Online      bool     `json:"online"`
	SameAccount bool     `json:"same_account"`
	Measurement
}
type Measurement struct {
	Path             string   `json:"path"`
	RTTMS            *float64 `json:"rtt_ms"`
	MeasuredAt       *int64   `json:"measured_at"`
	MeasurementState string   `json:"measurement_state"`
	DERPRegion       string   `json:"derp_region,omitempty"`
	TargetIP         string   `json:"target_ip,omitempty"`
}

func emptySnapshot() Snapshot {
	return Snapshot{BackendState: "Stopped", LocalAddresses: []string{}, Peers: []Peer{}}
}
func newMeasurement() Measurement {
	return Measurement{Path: "unknown", MeasurementState: "unmeasured"}
}
func timeout(ms int) (time.Duration, error) {
	if ms == 0 {
		ms = 10000
	}
	if ms < 1 || ms > 60000 {
		return 0, fail("invalid_request")
	}
	return time.Duration(ms) * time.Millisecond, nil
}

func InvalidRequest() error { return fail("invalid_request") }
func IOResponse(count int, from string, err error) []byte {
	out, _ := json.Marshal(Response{OK: err == nil, Result: struct {
		Count int    `json:"count"`
		From  string `json:"from"`
	}{count, from}, Error: publicError(err)})
	return out
}
