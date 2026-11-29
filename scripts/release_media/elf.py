# SPDX-License-Identifier: AGPL-3.0-only
"""读取ELF符号、SONAME和装载段指纹，不装载DSO。"""
import hashlib
import struct


def details(data):
    if data[:7] != b'\x7fELF\x02\x01\x01':
        raise ValueError('需要ELF64 little-endian')
    phoff, shoff = struct.unpack_from('<QQ', data, 32)
    phsize, phnum, shsize, shnum = struct.unpack_from('<HHHH', data, 54)
    loads, dynamic = [], []
    for i in range(phnum):
        p = struct.unpack_from('<IIQQQQQQ', data, phoff + i * phsize)
        if p[0] == 1:
            loads.append(p)
        elif p[0] == 2:
            dynamic = [struct.unpack_from('<qQ', data, pos) for pos in range(p[2], p[2] + p[5], 16)]
    table = dict(dynamic)
    strings = next((data[p[2] + table[5] - p[3]:p[2] + table[5] - p[3] + table[10]]
                    for p in loads if p[3] <= table[5] < p[3] + p[5]), None)
    if strings is None:
        raise ValueError('ELF动态字符串表缺失')
    def string(pool, offset):
        end = pool.find(b'\0', offset)
        if offset < 0 or end < offset:
            raise ValueError('ELF字符串损坏')
        return pool[offset:end].decode('ascii')
    soname = string(strings, table[14]) if 14 in table else None
    sections = [struct.unpack_from('<IIQQQQIIQQ', data, shoff + i * shsize) for i in range(shnum)]
    exports = set()
    for section in sections:
        if section[1] != 11:
            continue
        linked = sections[section[6]]
        pool = data[linked[4]:linked[4] + linked[5]]
        for pos in range(section[4], section[4] + section[5], section[9]):
            name, info, other, index, _, _ = struct.unpack_from('<IBBHQQ', data, pos)
            if index and (info >> 4) in (1, 2) and (other & 3) in (0, 3):
                exports.add(string(pool, name))
    digest = hashlib.sha256()
    for p in loads:
        segment = bytearray(data[p[2]:p[2] + p[5]])
        if p[2] == 0:
            # strip只改变节表定位；装载段中的实际代码和数据仍应逐字节一致。
            segment[40:48] = b'\0' * 8
            segment[58:64] = b'\0' * 6
        digest.update(segment)
    return {'soname': soname, 'exports': sorted(exports), 'load_sha256': digest.hexdigest()}
