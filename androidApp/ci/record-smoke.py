# SPDX-License-Identifier: AGPL-3.0-only
"""保留每个模拟器的真实测试结果。"""
import hashlib
import json
import os
from pathlib import Path

dist = Path("dist")
report = {
    "api": os.environ["API"], "expected_page_size": os.environ["PAGES"],
    "success": (dist / "smoke-passed.txt").exists(),
    "run_url": f"https://github.com/{os.environ['GITHUB_REPOSITORY']}/actions/runs/{os.environ['GITHUB_RUN_ID']}",
}
(dist / "smoke-info.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
with (dist / "SHA256SUMS").open("w", encoding="utf-8") as output:
    for path in sorted(dist.glob("*")):
        if path.is_file() and path.name != "SHA256SUMS":
            output.write(hashlib.sha256(path.read_bytes()).hexdigest() + "  " + path.name + "\n")
