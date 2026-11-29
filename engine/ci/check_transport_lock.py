# SPDX-License-Identifier: AGPL-3.0-only
"""仅在云端生成 lock 后执行，避免引擎悄然引用迁移前的协议。"""
from pathlib import Path
import tomllib

packages = tomllib.loads((Path(__file__).resolve().parents[1] / "Cargo.lock").read_text())["package"]
for name, version in {"quinn": "0.11.12", "quinn-proto": "0.11.19", "quinn-udp": "0.5.16",
                      "rustls": "0.23.46", "rustls-webpki": "0.103.17", "ring": "0.17.14",
                      "serde": "1.0.229", "serde_json": "1.0.154"}.items():
    assert [p["version"] for p in packages if p["name"] == name] == [version], name
print("引擎标准传输依赖 lock 一致")
