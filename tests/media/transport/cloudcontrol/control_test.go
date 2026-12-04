// SPDX-License-Identifier: AGPL-3.0-only
package cloudcontrol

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

func TestMediaRouteControl(t *testing.T) {
	if os.Getenv("GITHUB_ACTIONS") != "true" || os.Getenv("RUNNER_ENVIRONMENT") != "github-hosted" || os.Getenv("OREACH_MEDIA_CLOUD_ACK") != "hosted-runner" {
		t.Fatal("仅真正云端执行")
	}
	key := os.Getenv("OREACH_TSNET_TEST_AUTH_KEY")
	if key == "" {
		t.Fatal("缺少临时测试key")
	}
	netns.SetEnabled(false)
	t.Cleanup(func() { netns.SetEnabled(true) })
	control := &testcontrol.Server{
		DERPMap:        integration.RunDERPAndSTUN(t, logger.Discard, "127.0.0.1"),
		RequireAuthKey: key, AllOnline: true, AllNodesSameUser: true,
		DNSConfig: &tailcfg.DNSConfig{Proxied: true}, MagicDNSDomain: "route57.ts.net", Logf: logger.Discard,
	}
	control.HTTPTestServer = httptest.NewUnstartedServer(control)
	control.HTTPTestServer.Start()
	t.Cleanup(control.HTTPTestServer.Close)
	ready, err := json.Marshal(map[string]string{"url": control.HTTPTestServer.URL})
	if err != nil {
		t.Fatal(err)
	}
	// 原子发布，避免启动器读到已创建但尚未写完的JSON。
	path := os.Getenv("OREACH_TSNET_CONTROL_READY")
	if err := os.WriteFile(path+".tmp", ready, 0600); err != nil {
		t.Fatal(err)
	}
	if err := os.Rename(path+".tmp", path); err != nil {
		t.Fatal(err)
	}
	until := time.Now().Add(15 * time.Minute)
	for time.Now().Before(until) {
		if _, err := os.Stat(os.Getenv("OREACH_TSNET_CONTROL_STOP")); err == nil {
			return
		}
		time.Sleep(50 * time.Millisecond)
	}
	t.Fatal("等待媒体测试结束超时")
}
