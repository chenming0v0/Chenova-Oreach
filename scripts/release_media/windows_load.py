# SPDX-License-Identifier: AGPL-3.0-only
"""仅在云端加载最终安装目录中的DLL，检查真实C ABI和tsnet版本。"""
import argparse
import ctypes
import os
from pathlib import Path
from common import dump, require_cloud
from native_contract import exports_for


def check(resources, output):
    require_cloud()
    if os.name != 'nt':
        raise ValueError('需要Windows云端')
    native = (resources / 'native').resolve()
    handles = []
    result = {}
    with os.add_dll_directory(str(native)):
        for name in ('oreach_engine.dll', 'oreach_media_client.dll', 'oreach_windows_media.dll', 'oreach_tsnet.dll'):
            lib = ctypes.WinDLL(str(native / name), winmode=0x1100)
            handles.append(lib)
            for symbol in exports_for(name):
                getattr(lib, symbol)
            if name == 'oreach_tsnet.dll':
                lib.oreach_tsnet_abi_version.restype = ctypes.c_uint32
                if lib.oreach_tsnet_abi_version() != 1:
                    raise ValueError('tsnet ABI版本错误')
            result[name] = dict(loaded=True, exports=sorted(exports_for(name)))
    dump(output, dict(status='passed', libraries=result, media_e2e='pending'))


if __name__ == '__main__':
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--resources', type=Path, required=True)
    p.add_argument('--output', type=Path, required=True)
    a = p.parse_args()
    check(a.resources, a.output)
