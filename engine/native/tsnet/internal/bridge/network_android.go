// SPDX-License-Identifier: AGPL-3.0-only
//go:build android

package bridge

import (
	"net"
	"net/netip"
	"sync/atomic"

	"tailscale.com/net/netmon"
)

type interfaceSnapshot struct{ interfaces []netmon.Interface }

var androidInterfaces atomic.Pointer[interfaceSnapshot]

func init() {
	// 官方替代入口避免 targetSdk 30+ 的 NETLINK_ROUTE 限制；只注册一次。
	netmon.RegisterInterfaceGetter(func() ([]netmon.Interface, error) {
		snapshot := androidInterfaces.Load()
		if snapshot == nil {
			return nil, fail("network_not_initialized")
		}
		return snapshot.interfaces, nil
	})
}
func platformReady() error {
	if androidInterfaces.Load() == nil {
		return fail("network_not_initialized")
	}
	return nil
}
func updateNetwork(state NetworkState) error {
	result := make([]netmon.Interface, 0, len(state.Interfaces))
	for _, v := range state.Interfaces {
		if v.Name == "" || v.Index < 1 || v.MTU < 1 {
			return fail("invalid_request")
		}
		flags := net.Flags(0)
		if v.Up {
			flags |= net.FlagUp | net.FlagRunning
		}
		if v.Loopback {
			flags |= net.FlagLoopback
		}
		if v.Multicast {
			flags |= net.FlagMulticast
		}
		if v.PointToPoint {
			flags |= net.FlagPointToPoint
		}
		addrs := make([]net.Addr, 0, len(v.Addresses))
		for _, address := range v.Addresses {
			prefix, err := netip.ParsePrefix(address)
			if err != nil {
				return fail("invalid_request")
			}
			bits := 128
			if prefix.Addr().Is4() {
				bits = 32
			}
			addrs = append(addrs, &net.IPNet{IP: net.IP(prefix.Addr().AsSlice()), Mask: net.CIDRMask(prefix.Bits(), bits)})
		}
		result = append(result, netmon.Interface{Interface: &net.Interface{Index: v.Index, MTU: v.MTU, Name: v.Name, Flags: flags}, AltAddrs: addrs})
	}
	if state.DefaultGateway != "" {
		if _, err := netip.ParseAddr(state.DefaultGateway); err != nil {
			return fail("invalid_request")
		}
	}
	androidInterfaces.Store(&interfaceSnapshot{result})
	netmon.UpdateLastKnownDefaultRouteInterface(state.DefaultInterface)
	netmon.UpdateLastKnownDefaultGateway(state.DefaultGateway)
	return nil
}
