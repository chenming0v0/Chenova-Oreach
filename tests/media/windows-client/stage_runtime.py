# SPDX-License-Identifier: AGPL-3.0-only
"""云端递归检查 PE imports，把 UCRT64 运行库和媒体依赖一并暂存。"""
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess


def stage_runtime(stage, roots):
    objdump = shutil.which("objdump")
    if not objdump:
        raise RuntimeError("需要云端 UCRT64 objdump 检查实际 DLL imports")
    system = Path(os.environ["SystemRoot"]) / "System32"
    available = {}
    for root in roots:
        for path in root.glob("*.dll"):
            available.setdefault(path.name.lower(), path)
    done = set()
    pending = list(stage.glob("*.exe")) + list(stage.glob("*.dll"))
    while pending:
        path = pending.pop()
        if path.name.lower() in done:
            continue
        done.add(path.name.lower())
        pe = subprocess.run([objdump, "-p", str(path)], check=True, capture_output=True, text=True).stdout
        for name in re.findall(r"DLL Name:\s*(\S+)", pe):
            if re.match(r"qt[56].*\.dll$", name, re.I):
                raise RuntimeError(f"Windows Moonlight sink 禁止 Qt 运行时依赖: {name}")
            dest = stage / name
            if dest.is_file():
                if name.lower() not in done:
                    pending.append(dest)
            elif name.lower() in available:
                shutil.copy2(available[name.lower()], dest)
                pending.append(dest)
            elif not ((system / name).is_file() or name.lower().startswith(("api-ms-", "ext-ms-"))):
                raise RuntimeError(f"缺少实际 PE 依赖 {path.name} -> {name}")
    (stage / "runtime-inventory.json").write_text(json.dumps({
        p.name: hashlib.sha256(p.read_bytes()).hexdigest() for p in stage.glob("*.dll")
    }, indent=2), encoding="utf-8")
