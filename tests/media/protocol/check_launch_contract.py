# SPDX-License-Identifier: AGPL-3.0-only
"""对实际补丁源码验证launch与建流使用同一配置，并复核取消/目的端口入口。"""
import argparse
from pathlib import Path
import re
ROOT = Path(__file__).resolve().parents[3]

def check(sources):
    upstream = (sources/'moonlight-embedded/libgamestream/client.c').read_text()
    bridge = (ROOT/'engine/media-client/native/client_bridge.c').read_text()
    assert 'gs_start_app(&c->server,&c->stream' in bridge
    assert 'LiStartConnection(&c->server.serverInfo,&c->stream' in bridge
    assert 'RAND_bytes((unsigned char*)config->remoteInputAesKey' in upstream
    assert 'memcpy(&rikeyid, config->remoteInputAesIv' in upstream
    assert 'LiGetLaunchUrlQueryParameters()' in upstream
    assert 'server->serverInfo.rtspSessionUrl = result' in upstream
    assert 'CRYPTO_memcmp(expected_hash, challenge_response_data, hash_length)' in upstream
    assert upstream.index('verifySignature(pairing_secret') < upstream.index('CRYPTO_memcmp(expected_hash') < upstream.index('oreach_gs_commit_candidate()')
    common = sources/'moonlight-common-c/src'
    connection = (common/'Connection.c').read_text()
    assert 'ConnectionInterrupted = oreach_moonlight_cancelled() != 0' in connection
    assert 'PltDetachThread(&terminationCallbackThread)' not in connection
    assert connection.index('PltJoinThread(&terminationCallbackThread)') < connection.index('cleanupPlatform();')
    for file, needle in [
        ('PlatformSockets.c', 'SET_PORT(&addr, oreach_moonlight_map_port(port, 0))'),
        ('PlatformSockets.c', 'SET_PORT(&connAddr, oreach_moonlight_map_port(targetPort, 1))'),
        ('ControlStream.c', 'enet_address_set_port(&remoteAddress, oreach_moonlight_map_port(ControlPortNumber, 1))'),
        ('RtspConnection.c', 'enet_address_set_port(&address, oreach_moonlight_map_port(RtspPortNumber, 1))'),
        ('VideoStream.c', 'SET_PORT(&saddr, oreach_moonlight_map_port(VideoPortNumber, 1))'),
        ('AudioStream.c', 'SET_PORT(&saddr, oreach_moonlight_map_port(AudioPortNumber, 1))'),
    ]:
        assert needle in (common/file).read_text(), file
    assert 'pollSocketsInterruptible(&pfd, 1, RTSP_RECEIVE_TIMEOUT_SEC * 1000)' in (common/'RtspConnection.c').read_text()
    stream = (ROOT/'engine/media-client/native/portability.c').read_text()
    assert 'c.stream.streamingRemotely=STREAM_CFG_REMOTE' in stream
    assert 'c.stream.encryptionFlags=ENCFLG_ALL' in stream
    # 取配置来源的字段，防止另建流配置遗漏或重生输入密钥。
    for name in ['width', 'height', 'fps', 'bitrate', 'packetSize', 'audioConfiguration', 'supportedVideoFormats']:
        assert re.search(r'c\.stream\.'+name+r'\s*=', stream), name
    return {'launch_key_and_iv': 'shared STREAM_CONFIGURATION', 'pairing_validation_order': 'signature then challenge then persistence', 'mapped_network_classes': ['tcp', 'enet-control', 'enet-rtsp', 'video-udp', 'audio-udp', 'local-address-udp'], 'cancel': 'HTTP wake and interruptible connect/RTSP poll'}

if __name__ == '__main__':
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--patched-sources', type=Path, required=True)
    a = p.parse_args()
    import json
    print(json.dumps(check(a.patched_sources), indent=2))
