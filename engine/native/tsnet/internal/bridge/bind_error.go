// SPDX-License-Identifier: AGPL-3.0-only
package bridge

import (
	"errors"
	"fmt"
	"net/netip"
	"syscall"

	"gvisor.dev/gvisor/pkg/tcpip"
)

// listenError仅处理真实Listen返回值，不将通用IO错误猜成端口冲突。
func listenError(err error, network string, address netip.AddrPort) error {
	if err == nil {
		return nil
	}
	if errors.Is(err, syscall.EADDRINUSE) {
		return fail("address_in_use")
	}
	// Tailscale v1.104.1的注册表/UDP Bind使用格式化字符串，丢失底层错误类型。
	// 精确匹配该固定版本及本次绑定参数，升级上游时由真实冲突回归约束。
	registeredNetwork := network
	if network == "udp" {
		registeredNetwork = "udp6"
		if address.Addr().Is4() {
			registeredNetwork = "udp4"
		}
	}
	duplicate := fmt.Sprintf("tsnet: listener already open for %s, %s", registeredNetwork, address)
	if err.Error() == duplicate {
		return fail("address_in_use")
	}
	if network == "udp" {
		local := tcpip.FullAddress{NIC: 1, Addr: tcpip.AddrFromSlice(address.Addr().AsSlice()), Port: address.Port()}
		conflict := fmt.Sprintf("netstack: Bind(%v): %v", local, &tcpip.ErrPortInUse{})
		if err.Error() == conflict {
			return fail("address_in_use")
		}
	}
	return err
}
