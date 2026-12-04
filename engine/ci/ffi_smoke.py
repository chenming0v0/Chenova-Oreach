# SPDX-License-Identifier: AGPL-3.0-only
"""仅供云端：生成的 Python UniFFI 绑定在两个进程间完成真实诊断。"""
import json
import subprocess
import queue
import threading
import sys


def call(engine, operation, payload=None):
    return json.loads(engine.request(operation, json.dumps(payload or {})))


def host():
    from oreach_engine import Engine
    engine = Engine(None)
    try:
        offer = call(engine, "listen", {"bind_addr": "127.0.0.1:0"})
        print(json.dumps(offer), flush=True)
        sys.stdin.readline()
    finally:
        engine.shutdown()


def run():
    from oreach_engine import Engine
    process = subprocess.Popen([sys.executable, __file__, "--host"], stdin=subprocess.PIPE,
                               stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
    engine = Engine(None)
    try:
        # 邀请仅走父子进程管道，不进入 CI 标准输出或产物。
        output = queue.Queue(maxsize=1)
        reader = threading.Thread(target=lambda: output.put(process.stdout.readline()), daemon=True)
        reader.start()
        try:
            line = output.get(timeout=15)
        except queue.Empty:
            raise RuntimeError("绑定监听进程启动超时") from None
        if not line:
            raise RuntimeError("绑定监听进程未返回邀请")
        offer = json.loads(line)
        info = call(engine, "info")
        assert info["version"] == "0.2.0-control2.1"
        assert info["protocol"] == "ornova/0.2"
        connection = call(engine, "connect", {"invite": offer["invite"]})
        assert connection["status"] == "connected"
        assert connection["protocol"] == "ornova/0.2"
        assert connection["transport"] == "quic-v1"
        assert len(connection["peer_public_key"]) == 43
        for message in ["ffi-two-process", "中文诊断", "x" * 495]:
            result = call(engine, "probe", {"message": message})
            assert result["message"] == message
            assert result["rtt_ms"] >= 0
        assert call(engine, "disconnect")["status"] == "idle"
    finally:
        engine.shutdown()
        try:
            process.communicate(input="stop\n", timeout=15)
        except subprocess.TimeoutExpired:
            process.kill()
            process.communicate()
            raise RuntimeError("绑定监听进程关闭超时") from None
    if process.returncode != 0:
        raise RuntimeError("绑定监听进程退出失败")
    print("UniFFI 双进程真实 QUIC/mTLS 诊断通过")


if __name__ == "__main__":
    if "--host" in sys.argv:
        host()
    else:
        run()
