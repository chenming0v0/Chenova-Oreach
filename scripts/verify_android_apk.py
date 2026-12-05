#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""校验最终 APK 的清单、ABI、原生依赖和 16 KB 对齐；签名交由 apksigner。"""

import argparse
import hashlib
import json
import struct
import sys
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path

ANDROID = "{http://schemas.android.com/apk/res/android}"
VERSION_NAME = "0.2.0-control2.1-beta.3.3"
VERSION_CODE = "7"
SYSTEM_LIBRARIES = {
    "libc.so", "libm.so", "libdl.so", "liblog.so", "libandroid.so", "libz.so",
    "libjnigraphics.so", "libEGL.so", "libGLESv2.so", "libGLESv3.so", "libOpenSLES.so",
    "libmediandk.so", "libvulkan.so", "libaaudio.so",
}


def require(condition, message):
    if not condition:
        raise ValueError(message)


def verify_manifest(path, abi, debug):
    manifest = ET.parse(path).getroot()
    expected_id = "io.github.chenming0v0.oreach.control2" + (".debug" if debug else "")
    require(manifest.get("package") == expected_id, "applicationId 不符合契约")
    require(manifest.get(ANDROID + "versionName") == VERSION_NAME, "versionName 不符合契约")
    require(manifest.get(ANDROID + "versionCode") == VERSION_CODE, "versionCode 不符合契约")
    sdk = manifest.find("uses-sdk")
    require(sdk is not None, "缺少 SDK 声明")
    require(sdk.get(ANDROID + "minSdkVersion") == "24", "minSdk 必须为 24")
    require(sdk.get(ANDROID + "targetSdkVersion") == "37", "targetSdk 必须为 37")
    application = manifest.find("application")
    require(application is not None, "缺少 application")
    require(application.get(ANDROID + "debuggable", "false") == str(debug).lower(), "debuggable 错误")
    require(application.get(ANDROID + "allowBackup") == "false", "安全存储禁止系统备份")
    require(application.get(ANDROID + "usesCleartextTraffic") == "false", "禁止明文网络标记缺失")
    permissions = {item.get(ANDROID + "name") for item in manifest.findall("uses-permission")}
    required = {
        "INTERNET", "ACCESS_NETWORK_STATE", "CHANGE_NETWORK_STATE", "ACCESS_LOCAL_NETWORK",
        "POST_NOTIFICATIONS", "FOREGROUND_SERVICE", "FOREGROUND_SERVICE_CONNECTED_DEVICE",
    }
    require({"android.permission." + item for item in required} <= permissions, "缺少网络或服务权限")
    service_name = "io.github.chenming0v0.oreach.android.service.SessionService"
    services = [item for item in application.findall("service") if item.get(ANDROID + "name") == service_name]
    require(len(services) == 1, "会话服务缺失或重名")
    service = services[0]
    require(service.get(ANDROID + "exported") == "false", "会话服务不得对外导出")
    service_type = service.get(ANDROID + "foregroundServiceType", "")
    # apkanalyzer 会把枚举输出为十进制或无固定补零宽度的十六进制。
    if service_type != "connectedDevice":
        try:
            service_type = int(service_type, 0)
        except ValueError:
            pass
    require(service_type in {"connectedDevice", 16}, "前台服务类型必须是 connectedDevice")
    activities = [item for item in application.findall("activity")
                  if item.get(ANDROID + "name") == "io.github.chenming0v0.oreach.android.MainActivity"]
    require(len(activities) == 1 and activities[0].get(ANDROID + "exported") == "true", "启动 Activity 配置错误")
    require(debug or abi == "arm64-v8a", "release 仅允许 arm64-v8a")
    return {"application_id": expected_id, "version": VERSION_NAME, "min_sdk": 24, "target_sdk": 37}


def verify_elf(data, name, abi):
    require(len(data) >= 64 and data[:7] == b"\x7fELF\x02\x01\x01", f"{name}: 需要 ELF64 little-endian")
    require(struct.unpack_from("<H", data, 16)[0] == 3, f"{name}: 必须是共享库")
    require(struct.unpack_from("<H", data, 18)[0] == {"arm64-v8a": 183, "x86_64": 62}[abi], f"{name}: ELF 架构错误")
    phoff = struct.unpack_from("<Q", data, 32)[0]
    phsize, phcount = struct.unpack_from("<HH", data, 54)
    require(phsize >= 56 and phcount > 0 and phoff + phsize * phcount <= len(data), f"{name}: 程序头损坏")
    segments = [struct.unpack_from("<IIQQQQQQ", data, phoff + i * phsize) for i in range(phcount)]
    loads = [s for s in segments if s[0] == 1]
    require(bool(loads), f"{name}: 缺少 PT_LOAD")
    for _, _, offset, address, _, size, memory_size, alignment in loads:
        require(offset + size <= len(data) and memory_size >= size, f"{name}: LOAD 超界")
        require(alignment >= 16384 and alignment & (alignment - 1) == 0, f"{name}: LOAD 对齐不足 16 KB")
        require((address - offset) % 16384 == 0, f"{name}: LOAD 地址与文件偏移未按 16 KB 对齐")
    dynamic = [s for s in segments if s[0] == 2]
    require(len(dynamic) == 1, f"{name}: 缺少动态段")
    offset, size = dynamic[0][2], dynamic[0][5]
    require(offset + size <= len(data) and size % 16 == 0, f"{name}: 动态段损坏")
    entries = []
    for pos in range(offset, offset + size, 16):
        tag, value = struct.unpack_from("<qQ", data, pos)
        if tag == 0:
            break
        entries.append((tag, value))
    else:
        raise ValueError(f"{name}: 动态段未结束")
    table = dict(entries)
    require(5 in table and 10 in table, f"{name}: 缺少动态字符串表")
    address, table_size = table[5], table[10]
    matches = [s for s in loads if s[3] <= address and address + table_size <= s[3] + s[5]]
    require(len(matches) == 1, f"{name}: 动态字符串表超界")
    start = matches[0][2] + address - matches[0][3]
    strings = data[start:start + table_size]
    needed = []
    for tag, value in entries:
        if tag == 1:
            end = strings.find(b"\0", value)
            require(0 <= value < len(strings) and end >= value, f"{name}: DT_NEEDED 损坏")
            needed.append(strings[value:end].decode("ascii"))
    return {"load_segments": len(loads), "needed": needed, "sha256": hashlib.sha256(data).hexdigest()}


def verify_apk(apk, manifest, abi, debug):
    result = verify_manifest(manifest, abi, debug)
    with zipfile.ZipFile(apk) as archive, apk.open("rb") as raw:
        names = archive.namelist()
        require(len(names) == len(set(names)), "APK 包含重复 ZIP 条目")
        require(archive.testzip() is None, "APK CRC 校验失败")
        required = {"AndroidManifest.xml", "classes.dex", f"lib/{abi}/liboreach_engine.so", f"lib/{abi}/libjnidispatch.so"}
        require(required <= set(names), f"APK 缺少条目：{sorted(required - set(names))}")
        require(archive.read("classes.dex").startswith(b"dex\n"), "DEX 头损坏")
        libraries = [name for name in names if name.startswith("lib/") and name.endswith(".so")]
        require({name.split('/')[1] for name in libraries} == {abi}, "APK 包含未经允许的 ABI")
        details = {}
        for name in libraries:
            entry = archive.getinfo(name)
            require(entry.compress_type == zipfile.ZIP_STORED, f"{name}: 原生库不得压缩")
            raw.seek(entry.header_offset)
            header = raw.read(30)
            require(header[:4] == b"PK\x03\x04", f"{name}: 本地 ZIP 头损坏")
            name_size, extra_size = struct.unpack_from("<HH", header, 26)
            require((entry.header_offset + 30 + name_size + extra_size) % 16384 == 0, f"{name}: ZIP 数据未按 16 KB 对齐")
            details[name] = verify_elf(archive.read(name), name, abi)
        available = {name.rsplit('/', 1)[1] for name in libraries} | SYSTEM_LIBRARIES
        for name, detail in details.items():
            require(set(detail["needed"]) <= available, f"{name}: 未打包依赖 {set(detail['needed']) - available}")
    with apk.open("rb") as source:
        digest = hashlib.file_digest(source, "sha256").hexdigest()
    result.update(abi=abi, debug=debug, libraries=details, apk_sha256=digest)
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    parser.add_argument("--manifest", required=True, type=Path, help="apkanalyzer manifest print 输出的 XML")
    parser.add_argument("--abi", choices=["arm64-v8a", "x86_64"], default="arm64-v8a")
    parser.add_argument("--debug", action="store_true")
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    try:
        result = verify_apk(args.apk, args.manifest, args.abi, args.debug)
    except (ValueError, OSError, struct.error, zipfile.BadZipFile, ET.ParseError) as error:
        print(f"APK 校验失败：{error}", file=sys.stderr)
        return 1
    report = json.dumps(result, ensure_ascii=False, indent=2) + "\n"
    if args.output:
        args.output.write_text(report, encoding="utf-8", newline="\n")
    print(report, end="")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
