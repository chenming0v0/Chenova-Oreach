# SPDX-License-Identifier: AGPL-3.0-only
"""真实 DLL/SO 装载、ABI 内存释放及幂等生命周期检查，不访问用户账号。"""
import ctypes as c
import json
import pathlib
import sys
import tempfile

lib = c.CDLL(str(pathlib.Path(sys.argv[1]).resolve()))
lib.oreach_tsnet_abi_version.restype = c.c_uint32
assert lib.oreach_tsnet_abi_version() == 1
lib.oreach_tsnet_call.argtypes = (c.c_char_p, c.c_size_t)
lib.oreach_tsnet_call.restype = c.c_void_p
lib.oreach_tsnet_free.argtypes = (c.c_void_p,)
lib.oreach_tsnet_close.argtypes = (c.c_uint64,)
lib.oreach_tsnet_shutdown_write.argtypes = (c.c_uint64, c.c_uint32, c.c_uint64)
lib.oreach_tsnet_shutdown_write.restype = c.c_void_p
pointer = lib.oreach_tsnet_shutdown_write(0, 1000, 0)
assert pointer
try:
    result = json.loads(c.string_at(pointer))
    assert not result['ok'] and result['error']['code'] == 'invalid_handle'
finally:
    lib.oreach_tsnet_free(pointer)

def call(request):
    payload = json.dumps(request).encode()
    pointer = lib.oreach_tsnet_call(payload, len(payload))
    assert pointer
    try:
        result = json.loads(c.string_at(pointer))
    finally:
        lib.oreach_tsnet_free(pointer)
    assert result["ok"], result.get("error")
    return result["result"]

with tempfile.TemporaryDirectory() as state:
    node = call({"op": "create", "config": {"state_dir": state, "hostname": "abi-ci"}})["handle"]
    token = call({"op": "cancel_new"})["handle"]
    call({"op": "cancel", "handle": token})
    call({"op": "stop", "handle": node, "timeout_ms": 1000})
    call({"op": "stop", "handle": node, "timeout_ms": 1000})
    for handle in (token, node, node):
        lib.oreach_tsnet_close(handle)
print("C ABI load/free/stop/close passed")
