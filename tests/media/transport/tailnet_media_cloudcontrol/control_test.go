// SPDX-License-Identifier: AGPL-3.0-only
package tailnetmediacloudcontrol

import (
	"encoding/json"
	"net/http/httptest"
	"os"
	"testing"
	"time"

	"tailscale.com/net/netns"
	"tailscale.com/tailcfg"
	"tailscale.com/tstest/integration"
	"tailscale.com/tstest/integration/testcontrol"
	"tailscale.com/types/logger"
)

// 真实官方控制服务；故障入口只在此云端测试进程读取文件。
func TestTailnetMediaControl(t *testing.T) {
	if os.Getenv("GITHUB_ACTIONS") != "true" || os.Getenv("RUNNER_ENVIRONMENT") != "github-hosted" || os.Getenv("OREACH_MEDIA_CLOUD_ACK") != "hosted-runner" {
		t.Fatal("仅真正云端执行")
	}
	auth := os.Getenv("OREACH_TSNET_TEST_AUTH_KEY")
	if auth == "" {
		t.Fatal("缺少临时auth key")
	}
	netns.SetEnabled(false)
	t.Cleanup(func() { netns.SetEnabled(true) })
	control := &testcontrol.Server{DERPMap: integration.RunDERPAndSTUN(t, logger.Discard, "127.0.0.1"), RequireAuthKey: auth, AllOnline: true, AllNodesSameUser: true, DNSConfig: &tailcfg.DNSConfig{Proxied: true}, MagicDNSDomain: "consent79.ts.net", Logf: logger.Discard}
	control.HTTPTestServer = httptest.NewUnstartedServer(control)
	control.HTTPTestServer.Start()
	t.Cleanup(control.HTTPTestServer.Close)
	ready, _ := json.Marshal(map[string]string{"url": control.HTTPTestServer.URL})
	path := os.Getenv("OREACH_TSNET_CONTROL_READY")
	if err := os.WriteFile(path+".tmp", ready, 0600); err != nil {
		t.Fatal(err)
	}
	if err := os.Rename(path+".tmp", path); err != nil {
		t.Fatal(err)
	}
	faultPath := os.Getenv("OREACH_TSNET_PEER_REMOVAL")
	var applied string
	until := time.Now().Add(20 * time.Minute)
	for time.Now().Before(until) {
		if _, err := os.Stat(os.Getenv("OREACH_TSNET_CONTROL_STOP")); err == nil {
			return
		}
		data, err := os.ReadFile(faultPath)
		if err == nil && string(data) != applied {
			var fault struct {
				Recipient  string `json:"recipient"`
				RemovePeer string `json:"remove_peer"`
			}
			if err := json.Unmarshal(data, &fault); err != nil {
				t.Fatal(err)
			}
			nodes := control.AllNodes()
			for _, dst := range nodes {
				for _, peer := range nodes {
					if string(dst.StableID) != fault.Recipient || string(peer.StableID) != fault.RemovePeer {
						continue
					}
					// 返回true只证明已排队；Rust还必须读取此Node真实snapshot确认移除。
					if !control.AddRawMapResponse(dst.Key, &tailcfg.MapResponse{PeersRemoved: []tailcfg.NodeID{peer.ID}}) {
						continue
					}
					applied = string(data)
					t.Logf("PeersRemoved enqueued recipient=%s peer=%s node_id=%d", dst.StableID, peer.StableID, peer.ID)
					if err := os.WriteFile(faultPath+".applied.tmp", data, 0600); err != nil {
						t.Fatal(err)
					}
					if err := os.Rename(faultPath+".applied.tmp", faultPath+".applied"); err != nil {
						t.Fatal(err)
					}
				}
			}
		}
		time.Sleep(50 * time.Millisecond)
	}
	t.Fatal("等待授权测试结束超时")
}
