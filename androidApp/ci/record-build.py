# SPDX-License-Identifier: AGPL-3.0-only
"""记录云端已解析的源码和工具链来源，并为最终分发文件生成校验和。"""
import hashlib
import json
import os
import re
import subprocess
from pathlib import Path

dist = Path("dist")
metadata = json.loads((dist / "cargo-metadata.json").read_text())
ornova = [p["source"] for p in metadata["packages"] if p["name"] == "ornova"]
if len(ornova) != 1 or not re.search(r"#[0-9a-f]{40}$", ornova[0] or ""):
    raise SystemExit("Expected one resolved Ornova git revision.")
data = {
    "version": "0.2.0-control2.1", "abi": os.environ["ABI"], "variant": os.environ["VARIANT"],
    "source_sha": subprocess.check_output(["git", "rev-parse", "HEAD"], text=True).strip(),
    "event_sha": os.environ["GITHUB_SHA"], "ornova_source": ornova[0],
    "run_url": f"https://github.com/{os.environ['GITHUB_REPOSITORY']}/actions/runs/{os.environ['GITHUB_RUN_ID']}",
    "run_attempt": os.environ["GITHUB_RUN_ATTEMPT"],
    "toolchain": {"rust": "1.100.1", "uniffi": "0.33.0", "gradle": "9.7.0", "agp": "9.3.1",
                  "kotlin": "2.4.21", "jdk": 21, "jvm_target": 17, "sdk": "37.0",
                  "build_tools": "37.0.0", "ndk": "28.2.13676358"},
    "runtime_validation": "pending separate emulator job; arm64 device validation not performed",
}
(dist / "build-info.json").write_text(json.dumps(data, indent=2) + "\n", encoding="utf-8")
with (dist / "SHA256SUMS").open("w", encoding="utf-8") as output:
    for path in sorted(dist.rglob("*")):
        if path.is_file() and path.name != "SHA256SUMS":
            output.write(hashlib.sha256(path.read_bytes()).hexdigest() + "  " + path.relative_to(dist).as_posix() + "\n")
