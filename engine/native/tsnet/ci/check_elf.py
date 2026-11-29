# SPDX-License-Identifier: AGPL-3.0-only
"""验证 Android arm64 ELF 的每个 LOAD 段满足 16KB 对齐。"""
import pathlib
import struct
import sys

p = pathlib.Path(sys.argv[1])
data = p.read_bytes()
assert data[:6] == b"\x7fELF\x02\x01", "expected little-endian ELF64"
assert struct.unpack_from("<H", data, 18)[0] == 183, "expected AArch64"
offset = struct.unpack_from("<Q", data, 32)[0]
size, count = struct.unpack_from("<HH", data, 54)
loads = 0
for i in range(count):
    kind, flags, file_offset, vaddr, _, filesz, memsz, align = struct.unpack_from("<IIQQQQQQ", data, offset + i * size)
    if kind == 1:
        loads += 1
        assert align >= 16384 and align % 16384 == 0, (i, align)
        assert file_offset % 16384 == vaddr % 16384, (i, file_offset, vaddr)
assert loads > 0
print(f"{p.name}: {loads} LOAD segments verified for 16KB")
