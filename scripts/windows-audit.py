# SPDX-License-Identifier: AGPL-3.0-only
"""审计镜像中的 PE 依赖并保留 JVM 依赖许可元数据。"""

import argparse
import hashlib
import json
import re
import shutil
import subprocess
import sys
import struct
import zipfile
from pathlib import Path


sys.path.insert(0, str(Path(__file__).resolve().parent / "release_media"))
from native_contract import require_exports
from common import require_cloud


def collect_jvm_licenses(jar_root: Path, destination: Path) -> None:
    inventory = []
    for jar_index, jar in enumerate(sorted(jar_root.rglob("*.jar")), 1):
        entries = []
        files = []
        with zipfile.ZipFile(jar) as archive:
            for entry in archive.infolist():
                name = entry.filename
                basename = name.rsplit("/", 1)[-1].lower()
                if entry.is_dir() or not basename.startswith(("license", "licence", "notice", "copying", "copyright")):
                    continue
                entries.append(name)
                # WiX的临时安装镜像路径较长；短文件名通过索引保留完整来源。
                relative = Path(f"{jar_index:04d}") / f"{len(entries):04d}.txt"
                target = destination / relative
                payload = archive.read(entry)
                target.parent.mkdir(parents=True, exist_ok=True)
                target.write_bytes(payload)
                files.append({"entry": name, "path": relative.as_posix(),
                              "sha256": hashlib.sha256(payload).hexdigest()})
        with jar.open("rb") as stream:
            jar_sha256 = hashlib.file_digest(stream, "sha256").hexdigest()
        inventory.append({"jar": jar.relative_to(jar_root).as_posix(), "sha256": jar_sha256,
                          "licenseEntries": entries, "licenseFiles": files})
    destination.mkdir(parents=True, exist_ok=True)
    (destination / "jar-license-index.json").write_text(json.dumps(inventory, indent=2) + "\n", encoding="utf-8")


def audit(root: Path, report: Path) -> None:
    require_cloud()
    dumpbin = shutil.which("dumpbin.exe")
    if not dumpbin:
        raise RuntimeError("需要 MSVC 开发环境中的 dumpbin.exe")
    dependencies = {}
    exports = {}
    unresolved = []
    # Windows 系统 DLL 与 API sets；VC CRT 必须随包，不能借用 runner 全局安装。
    system = set((
        "advapi32 avrt bcrypt bcryptprimitives cabinet cfgmgr32 combase comctl32 comdlg32 "
        "crypt32 cryptbase cryptnet cryptsp dbgcore dbgeng dbghelp dhcpcsvc dinput8 dnsapi "
        "dsound dwmapi dxgi dxva2 d3d9 d3d11 d3d12 d3dcompiler_47 dwrite faultrep "
        "gdi32 gdi32full glu32 hid imm32 iphlpapi kernel32 kernelbase mf mfplat "
        "mfreadwrite mfuuid mpr msimg32 msi msvcrt mswsock ncrypt netapi32 normaliz "
        "ntdll ole32 oleaut32 opengl32 powrprof propsys psapi rpcrt4 secur32 "
        "setupapi shell32 shlwapi sspicli ucrtbase user32 userenv usp10 uxtheme "
        "version windowscodecs winhttp wininet winmm winspool winscard wintrust wldap32 "
        "ws2_32 wsock32 wtsapi32"
    ).split())
    native = [path for path in root.rglob("*") if path.suffix.lower() in {".exe", ".dll"}]
    for path in sorted(native):
        with path.open("rb") as stream:
            stream.seek(0x3C)
            offset = struct.unpack("<I", stream.read(4))[0]
            stream.seek(offset + 4)
            if struct.unpack("<H", stream.read(2))[0] != 0x8664:
                raise ValueError("发行运行库不是x64：" + str(path))
        if path.name.startswith("oreach_"):
            export_text = subprocess.check_output([dumpbin, "/exports", str(path)], text=True, errors="replace")
            symbols = re.findall(r"^\s+\d+\s+[0-9A-F]+\s+[0-9A-F]+\s+(\w+)", export_text, re.MULTILINE)
            require_exports(path.name, symbols)
            exports[path.relative_to(root).as_posix()] = symbols
        result = subprocess.run([dumpbin, "/dependents", str(path)], check=True, capture_output=True, text=True, errors="replace")
        names = re.findall(r"^\s+([\w.\-]+\.dll)\s*$", result.stdout, re.MULTILINE | re.IGNORECASE)
        dependencies[path.relative_to(root).as_posix()] = names
        for name in names:
            lowered = name.lower()
            if lowered.startswith(("api-ms-win-", "ext-ms-win-")) or lowered[:-4] in system:
                continue
            # JRE 自身会将 runtime/bin 与 runtime/bin/server 纳入其原生库搜索；
            # 引擎依赖必须在 DLL 同目录。
            candidates = [path.parent / name]
            if path.is_relative_to(root / "runtime"):
                candidates += [root / "runtime/bin" / name, root / "runtime/bin/server" / name]
            if not any(candidate.is_file() for candidate in candidates):
                unresolved.append(f"{path.relative_to(root)} -> {name}")
    report.parent.mkdir(parents=True, exist_ok=True)
    report.write_text(json.dumps({"dependencies": dependencies, "unresolved": unresolved, "exports": exports}, indent=2) + "\n", encoding="utf-8")
    if unresolved:
        raise RuntimeError("发行镜像缺少非系统依赖：" + "; ".join(unresolved))


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    licenses = commands.add_parser("licenses")
    licenses.add_argument("jars", type=Path)
    licenses.add_argument("destination", type=Path)
    pe = commands.add_parser("pe")
    pe.add_argument("image", type=Path)
    pe.add_argument("report", type=Path)
    options = parser.parse_args()
    if options.command == "licenses":
        collect_jvm_licenses(options.jars, options.destination)
    else:
        audit(options.image, options.report)


if __name__ == "__main__":
    main()
