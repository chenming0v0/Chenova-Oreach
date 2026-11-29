# SPDX-License-Identifier: AGPL-3.0-only
"""读取 llvm-readelf 的文本输出，验证每个 LOAD 段实际满足 16 KiB。"""
from pathlib import Path
import sys

lines = Path(sys.argv[1]).read_text(encoding="utf-8").splitlines()
segments = [line.split() for line in lines if line.strip().startswith("LOAD ")]
if not segments:
    raise SystemExit("ELF 没有 LOAD 段")
for fields in segments:
    offset, address, alignment = int(fields[1], 16), int(fields[2], 16), int(fields[-1], 16)
    if alignment < 16384 or offset % 16384 != address % 16384:
        raise SystemExit("ELF LOAD 段不满足 16 KiB 页对齐")
print(f"ELF 页对齐通过: {len(segments)} 个 LOAD 段")
