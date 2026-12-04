# SPDX-License-Identifier: AGPL-3.0-only
"""文件级 PE 架构/UMDF 导出核验；不加载二进制。"""
import argparse
import json
import struct
from pathlib import Path


def inspect(path):
    data = path.read_bytes()
    if data[:2] != b'MZ': raise ValueError('missing MZ')
    pe = struct.unpack_from('<I', data, 60)[0]
    if data[pe:pe+4] != b'PE\0\0': raise ValueError('missing PE')
    machine, sections = struct.unpack_from('<HH', data, pe+4)
    optional_size = struct.unpack_from('<H', data, pe+20)[0]
    optional = pe+24
    if machine != 0x8664 or struct.unpack_from('<H', data, optional)[0] != 0x20b: raise ValueError('amd64 PE32+ required')
    section_table = optional+optional_size
    def offset(rva):
        for i in range(sections):
            base = section_table+i*40
            size, address, raw_size, raw = struct.unpack_from('<IIII', data, base+8)
            if address <= rva < address+max(size, raw_size): return raw+rva-address
        raise ValueError('unmapped RVA')
    rva, _ = struct.unpack_from('<II', data, optional+112)
    exports = []
    if rva:
        table = offset(rva)
        count = struct.unpack_from('<I', data, table+24)[0]
        names = offset(struct.unpack_from('<I', data, table+32)[0])
        for i in range(count):
            pos = offset(struct.unpack_from('<I', data, names+i*4)[0])
            exports.append(data[pos:data.index(b'\0', pos)].decode('ascii'))
    cert, cert_size = struct.unpack_from('<II', data, optional+112+4*8)
    return {'file': path.name, 'machine': 'amd64', 'exports': exports, 'embedded_certificate_bytes': cert_size if cert else 0}


if __name__ == '__main__':
    parser = argparse.ArgumentParser(); parser.add_argument('file', type=Path); parser.add_argument('--driver', action='store_true'); parser.add_argument('--unsigned', action='store_true')
    args = parser.parse_args(); result = inspect(args.file)
    if args.driver and 'FxDriverEntryUm' not in result['exports']: raise ValueError('UMDF entry export missing')
    if args.unsigned and result['embedded_certificate_bytes']: raise ValueError('unsigned build unexpectedly signed')
    print(json.dumps(result, indent=2))
