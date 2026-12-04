// SPDX-License-Identifier: AGPL-3.0-only
package bridge

type NetworkState struct {
	DefaultInterface string             `json:"default_interface"`
	DefaultGateway   string             `json:"default_gateway"`
	Interfaces       []NetworkInterface `json:"interfaces"`
}
type NetworkInterface struct {
	Index        int      `json:"index"`
	MTU          int      `json:"mtu"`
	Name         string   `json:"name"`
	Up           bool     `json:"up"`
	Loopback     bool     `json:"loopback"`
	Multicast    bool     `json:"multicast"`
	PointToPoint bool     `json:"point_to_point"`
	Addresses    []string `json:"addresses"`
}

func (r *Runtime) network(state NetworkState) error {
	if err := updateNetwork(state); err != nil {
		return err
	}
	r.mu.Lock()
	defer r.mu.Unlock()
	for _, e := range r.entries {
		n, ok := e.value.(*node)
		if !ok || n.closed.Load() {
			continue
		}
		select {
		case <-n.ready:
			if n.startErr == nil {
				n.server.Sys().NetMon.Get().InjectEvent()
			}
		default:
		}
	}
	return nil
}
