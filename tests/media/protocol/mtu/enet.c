// SPDX-License-Identifier: AGPL-3.0-only
// 使用上游CONNECT/VERIFY_CONNECT与可靠分片，不另实现控制协议。
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <enet/enet.h>
#define CHECK(v) do { if (!(v)) { fprintf(stderr, "check failed: %s:%d: %s\n", __FILE__, __LINE__, #v); exit(1); } } while (0)
static ENetHost *hosts[2];
static size_t max_udp[2];
static enet_uint32 expected_mtu;
static int ENET_CALLBACK observe(ENetHost *host, ENetEvent *event) {
    (void)event;
    const int i = host == hosts[0] ? 0 : 1;
    CHECK(host->receivedDataLength <= expected_mtu);
    if (host->receivedDataLength > max_udp[i]) max_udp[i] = host->receivedDataLength;
    return 0;
}
static void exercise(enet_uint32 client_mtu, enet_uint32 server_mtu) {
    ENetAddress address;
    memset(&address, 0, sizeof(address));
    CHECK(enet_address_set_host(&address, "127.0.0.1") == 0);
    CHECK(enet_address_set_port(&address, 0) == 0);
    hosts[0] = enet_host_create(AF_INET, &address, 1, 1, 0, 0);
    hosts[1] = enet_host_create(AF_INET, &address, 1, 1, 0, 0);
    CHECK(hosts[0] && hosts[1]);
    CHECK(hosts[0]->mtu == 900 && hosts[1]->mtu == 900);
    hosts[0]->mtu = client_mtu;
    hosts[1]->mtu = server_mtu;
    expected_mtu = client_mtu < server_mtu ? client_mtu : server_mtu;
    memset(max_udp, 0, sizeof(max_udp));
    hosts[0]->intercept = observe;
    hosts[1]->intercept = observe;
    ENetPeer *peers[2] = {enet_host_connect(hosts[0], &hosts[1]->address, 1, 73), NULL};
    CHECK(peers[0]);
    int connected[2] = {0, 0};
    enet_uint32 deadline = enet_time_get() + 5000;
    while (!connected[0] || !connected[1]) {
        CHECK((int)(deadline - enet_time_get()) > 0);
        for (int i = 0; i < 2; ++i) {
            ENetEvent event;
            int rc = enet_host_service(hosts[i], &event, 1);
            CHECK(rc >= 0);
            if (rc && event.type == ENET_EVENT_TYPE_CONNECT) {
                connected[i] = 1;
                peers[i] = event.peer;
                CHECK(peers[i]->mtu == expected_mtu);
            }
        }
    }
    unsigned char data[8192];
    for (unsigned i = 0; i < sizeof(data); ++i) data[i] = (unsigned char)(i % 251);
    for (int i = 0; i < 2; ++i) {
        ENetPacket *packet = enet_packet_create(data, sizeof(data), ENET_PACKET_FLAG_RELIABLE);
        CHECK(packet && enet_peer_send(peers[i], 0, packet) == 0);
        enet_host_flush(hosts[i]);
    }
    int received[2] = {0, 0};
    deadline = enet_time_get() + 5000;
    while (!received[0] || !received[1]) {
        CHECK((int)(deadline - enet_time_get()) > 0);
        for (int i = 0; i < 2; ++i) {
            ENetEvent event;
            int rc = enet_host_service(hosts[i], &event, 1);
            CHECK(rc >= 0);
            if (rc && event.type == ENET_EVENT_TYPE_RECEIVE) {
                CHECK(event.packet->dataLength == sizeof(data));
                CHECK(memcmp(event.packet->data, data, sizeof(data)) == 0);
                enet_packet_destroy(event.packet);
                received[i] = 1;
            }
        }
    }
    CHECK(max_udp[0] == expected_mtu && max_udp[1] == expected_mtu);
    printf("{\"kind\":\"real-enet-udp\",\"negotiated_mtu\":%u,\"client_received_max\":%zu,\"server_received_max\":%zu,\"media_presented\":false}\n", expected_mtu, max_udp[0], max_udp[1]);
    enet_host_destroy(hosts[0]);
    enet_host_destroy(hosts[1]);
}
int main(void) {
    CHECK(getenv("GITHUB_ACTIONS") && !strcmp(getenv("GITHUB_ACTIONS"), "true"));
    CHECK(getenv("RUNNER_ENVIRONMENT") && !strcmp(getenv("RUNNER_ENVIRONMENT"), "github-hosted"));
    CHECK(enet_initialize() == 0);
    CHECK(ENET_HOST_DEFAULT_MTU == 900);
    exercise(900, 1400);
    exercise(1400, 1400);
    exercise(576, 1400);
    enet_deinitialize();
    return 0;
}
