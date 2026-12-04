# SPDX-License-Identifier: AGPL-3.0-only
"""验证实际 Windows 镜像、创建完整便携 ZIP 并封存交付哈希。"""

import argparse
import hashlib
import json
import os
import struct
import sys
import tomllib
import zipfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent / "release_media"))
from windows import verify_compliance, verify_packaged
from candidate import record as record_candidate
from common import release_status

VERSION = "0.2.0-control2.1"
PRODUCT = "ChenovaOreachControl2"
PREFIX = f"Chenova-Oreach-v{VERSION}-windows-x64"


def pe_machine(path: Path) -> int:
    with path.open("rb") as stream:
        if stream.read(2) != b"MZ":
            raise ValueError(f"不是 PE 文件：{path}")
        stream.seek(0x3C)
        stream.seek(struct.unpack("<I", stream.read(4))[0])
        if stream.read(4) != b"PE\0\0":
            raise ValueError(f"缺少 PE 签名：{path}")
        return struct.unpack("<H", stream.read(2))[0]


def verify_image(root: Path) -> Path:
    for name in [f"{PRODUCT}.exe", "runtime/bin/server/jvm.dll", f"app/{PRODUCT}.cfg"]:
        path = root / name
        if not path.is_file() or path.stat().st_size == 0:
            raise ValueError(f"镜像缺少有效文件：{path}")
    dlls = list(root.rglob("oreach_engine.dll"))
    if len(dlls) != 1:
        raise ValueError(f"镜像需要唯一引擎 DLL，实际 {len(dlls)}")
    for path in [root / f"{PRODUCT}.exe", root / "runtime/bin/server/jvm.dll", dlls[0]]:
        if pe_machine(path) != 0x8664:
            raise ValueError(f"镜像不是 x64：{path}")
    resources = dlls[0].parent.parent
    if resources != root / "app/resources":
        raise ValueError("媒体资源必须位于Compose的app/resources安装根")
    verify_packaged(resources)
    cfg = (root / f"app/{PRODUCT}.cfg").read_text(encoding="utf-8")
    if "io.github.chenming0v0.oreach.desktop.MainKt" not in cfg or "compose.application.resources.dir" not in cfg:
        raise ValueError("启动器未配置桌面入口或 Compose 资源目录")
    for pattern in ["runtime/legal/*/LICENSE", "app/*.jar", "**/licenses/AGPL-3.0.txt", "**/NOTICE.txt", "**/rust-dependencies.json", "**/jvm-dependencies.txt"]:
        if not any(path.is_file() for path in root.glob(pattern)):
            raise ValueError(f"镜像缺少 {pattern}")
    print(f"镜像结构、x64 和许可检查通过：{root}")
    return dlls[0]


def package(root: Path, dist: Path) -> None:
    verify_image(root)
    dist.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(dist / f"{PREFIX}-portable.zip", "w", zipfile.ZIP_DEFLATED, compresslevel=6) as archive:
        for path in sorted(root.rglob("*")):
            if path.is_file():
                archive.write(path, f"{PRODUCT}/{path.relative_to(root).as_posix()}")


def read_report(dist: Path, name: str) -> dict:
    return json.loads((dist / "checks" / name).read_text(encoding="utf-8-sig"))


def finalize(dist: Path, tools: Path | None = None, installed: bool = True, compliance: bool = True) -> None:
    if compliance:
        # 运行镜像不再内嵌对应源码；正式交付必须随附独立源码目录并通过哈希核对。
        verify_compliance(dist / "media-compliance")
    required = [f"{PREFIX}-portable.zip", "Cargo.lock",
                f"Chenova-Oreach-v{VERSION}-source.zip", f"Chenova-Oreach-v{VERSION}-native-sources.zip"]
    if installed:
        required.insert(0, f"{PREFIX}-setup.exe")
    for name in required:
        path = dist / name
        if not path.is_file() or path.stat().st_size == 0:
            raise ValueError(f"缺少交付文件：{path}")
    # jpackage 安装引导器可为 x86，应用、JVM 和引擎仍必须是 x64。
    if installed and pe_machine(dist / f"{PREFIX}-setup.exe") not in {0x14C, 0x8664}:
        raise ValueError("安装 EXE 架构不可识别")
    reports = ["image-self-test.json", "portable-self-test.json", "restored-media-dependency.json"]
    if installed:
        reports.append("installed-self-test.json")
    for name in reports:
        report = read_report(dist, name)
        if report.get("ok") is not True or report.get("version") != VERSION:
            raise ValueError(f"引擎诊断未通过：{name}")
        if report.get("mediaPlatformConfigured") is not True:
            raise ValueError(f"应用媒体初始化未通过：{name}")
        if not report.get("dpapiRoundTrip") or not report.get("identityPersistence"):
            raise ValueError(f"安全存储验收未通过：{name}")
        if report["connection"]["status"] != "connected" or not report["probe"]["message"]:
            raise ValueError(f"M1 回环验收未通过：{name}")
    loads = ("image", "portable", "installed") if installed else ("image", "portable")
    for name in loads:
        native = read_report(dist, name + "-media-load.json")
        if native.get("status") != "passed" or len(native.get("libraries", {})) != 4:
            raise ValueError("实际媒体DLL装载未通过：" + name)
    missing = read_report(dist, "missing-dll.json")
    if missing.get("ok") is not False or "缺少引擎文件" not in missing.get("error", ""):
        raise ValueError("缺库失败路径没有被正确验收")
    missing_media = read_report(dist, "missing-media-dependency.json")
    if missing_media.get("ok") is not False or "Windows 媒体 DLL 加载失败" not in missing_media.get("error", ""):
        raise ValueError("应用媒体依赖缺失没有被正确验收")
    ui = read_report(dist, "ui-smoke.json")
    if ui.get("status") == "skipped":
        if ui.get("reason") != "headless":
            raise ValueError("UI 跳过原因不属于无图形环境")
    elif ui.get("ok") is not True or ui.get("firstFrameRendered") is not True:
        raise ValueError("UI 首帧验收失败")
    else:
        screenshot = dist / "checks/ui-smoke.png"
        if screenshot.read_bytes()[:8] != b"\x89PNG\r\n\x1a\n":
            raise ValueError("UI 首帧 PNG 无效")
    dependencies = read_report(dist, "pe-dependencies.json")
    if not dependencies.get("dependencies") or dependencies.get("unresolved"):
        raise ValueError("PE 依赖审计未通过")
    installer_report = None
    if installed:
        installer_report = read_report(dist, "installer.json")
        if installer_report.get("installed") is not True or installer_report.get("uninstalled") is not True:
            raise ValueError("安装器安装/卸载没有完成")
    lock = tomllib.loads((dist / "Cargo.lock").read_text(encoding="utf-8"))
    ornova = [package for package in lock["package"] if package["name"] == "ornova"]
    if len(ornova) != 1 or not ornova[0].get("source", "").startswith("git+") or "#" not in ornova[0]["source"]:
        raise ValueError("Cargo.lock 缺少唯一 Ornova git 提交记录")
    metadata = {
        "status": release_status(),
        "media_e2e": "pending-production-app-acceptance",
        "virtual_display": "blocked-signature-device-acceptance",
        "version": VERSION,
        "installerVersion": "0.1.0" if installed else None,
        "platform": "windows-x64",
        "distribution": "installer" if installed else "portable-preview",
        "commit": os.environ["GITHUB_SHA"],
        "ornovaSource": ornova[0]["source"],
        "ref": os.environ["GITHUB_REF"],
        "runUrl": f'https://github.com/{os.environ["GITHUB_REPOSITORY"]}/actions/runs/{os.environ["GITHUB_RUN_ID"]}',
        "run_attempt": os.environ["GITHUB_RUN_ATTEMPT"],
        "tools": json.loads(tools.read_text(encoding="utf-8-sig")) if tools else None,
        "uiSmoke": ui["status"],
        "installer": installer_report,
        "m1Evidence": "两个同机真实引擎端点进行 UDP 握手与加密消息往返",
    }
    (dist / "build-info.json").write_text(json.dumps(metadata, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    record_candidate("windows", dist, installer=installed)
    files = sorted(path for path in dist.rglob("*") if path.is_file() and path.name != "SHA256SUMS")
    hashes = []
    for path in files:
        with path.open("rb") as stream:
            digest = hashlib.file_digest(stream, "sha256").hexdigest()
        hashes.append(f"{digest}  {path.relative_to(dist).as_posix()}")
    (dist / "SHA256SUMS").write_text("\n".join(hashes) + "\n", encoding="utf-8")
    print(f"交付封存完成：{len(files)} 个文件。")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    image_parser = commands.add_parser("image")
    image_parser.add_argument("image", type=Path)
    zip_parser = commands.add_parser("package")
    zip_parser.add_argument("image", type=Path)
    zip_parser.add_argument("dist", type=Path)
    final_parser = commands.add_parser("finalize")
    final_parser.add_argument("dist", type=Path)
    final_parser.add_argument("--tools", type=Path, required=True)
    preview_parser = commands.add_parser("finalize-preview")
    preview_parser.add_argument("dist", type=Path)
    options = parser.parse_args()
    if options.command == "image":
        verify_image(options.image)
    elif options.command == "package":
        package(options.image, options.dist)
    elif options.command == "finalize":
        finalize(options.dist, options.tools)
    else:
        # 预览镜像没有 EXE 安装器，也不随附对应源码；只封存镜像/便携ZIP与既有诊断。
        finalize(options.dist, installed=False, compliance=False)


if __name__ == "__main__":
    main()
