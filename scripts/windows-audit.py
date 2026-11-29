# SPDX-License-Identifier: AGPL-3.0-only
"""审计镜像中的 PE 依赖并保留 JVM 依赖许可元数据。"""

import argparse
import json
import re
import shutil
import subprocess
import zipfile
from pathlib import Path


def collect_jvm_licenses(jar_root: Path, destination: Path) -> None:
    inventory = []
    for jar in sorted(jar_root.rglob("*.jar")):
        entries = []
        with zipfile.ZipFile(jar) as archive:
            for name in archive.namelist():
                basename = name.rsplit("/", 1)[-1].lower()
                if name.endswith("/") or not basename.startswith(("license", "licence", "notice", "copying", "copyright")):
                    continue
                entries.append(name)
                target = destination / jar.name / name
                if not target.resolve().is_relative_to(destination.resolve()):
                    raise ValueError(f"JAR 许可路径越界：{jar.name}/{name}")
                target.parent.mkdir(parents=True, exist_ok=True)
                target.write_bytes(archive.read(name))
        inventory.append({"jar": jar.name, "licenseEntries": entries})
    destination.mkdir(parents=True, exist_ok=True)
    (destination / "jar-license-index.json").write_text(json.dumps(inventory, indent=2) + "\n", encoding="utf-8")


def audit(root: Path, report: Path) -> None:
    dumpbin = shutil.which("dumpbin.exe")
    if not dumpbin:
        raise RuntimeError("需要 MSVC 开发环境中的 dumpbin.exe")
    dependencies = {}
    unresolved = []
    # Windows 系统 DLL 与 API sets；VC CRT 必须随包，不能借用 runner 全局安装。
    system = set((
        "advapi32 avrt bcrypt bcryptprimitives cabinet cfgmgr32 comctl32 comdlg32 "
        "crypt32 cryptbase cryptnet cryptsp dbgcore dbghelp dhcpcsvc dinput8 dnsapi "
        "dsound dwmapi dxgi dxva2 d3d9 d3d11 d3d12 d3dcompiler_47 dwrite faultrep "
        "gdi32 gdi32full glu32 hid imm32 iphlpapi kernel32 kernelbase mf mfplat "
        "mfreadwrite mfuuid mpr msimg32 msvcrt mswsock ncrypt netapi32 normaliz "
        "ntdll ole32 oleaut32 opengl32 powrprof propsys psapi rpcrt4 secur32 "
        "setupapi shell32 shlwapi sspicli ucrtbase user32 userenv usp10 uxtheme "
        "version windowscodecs winhttp wininet winmm winspool wintrust wldap32 "
        "ws2_32 wtsapi32"
    ).split())
    native = [path for path in root.rglob("*") if path.suffix.lower() in {".exe", ".dll"}]
    for path in sorted(native):
        result = subprocess.run([dumpbin, "/dependents", str(path)], check=True, capture_output=True, text=True, errors="replace")
        names = re.findall(r"^\s+([\w.\-]+\.dll)\s*$", result.stdout, re.MULTILINE | re.IGNORECASE)
        dependencies[path.relative_to(root).as_posix()] = names
        for name in names:
            lowered = name.lower()
            if lowered.startswith(("api-ms-win-", "ext-ms-win-")) or lowered[:-4] in system:
                continue
            # JRE 自身会将 runtime/bin 纳入其原生库搜索；引擎依赖必须在 DLL 同目录。
            candidates = [path.parent / name]
            if path.is_relative_to(root / "runtime"):
                candidates.append(root / "runtime/bin" / name)
            if not any(candidate.is_file() for candidate in candidates):
                unresolved.append(f"{path.relative_to(root)} -> {name}")
    report.parent.mkdir(parents=True, exist_ok=True)
    report.write_text(json.dumps({"dependencies": dependencies, "unresolved": unresolved}, indent=2) + "\n", encoding="utf-8")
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
