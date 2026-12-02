# SPDX-License-Identifier: AGPL-3.0-only
"""检查 Windows 镜像、创建便携包并准备晋级所需的候选材料。"""

import argparse
import os
import struct
import sys
import zipfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent / "release_media"))
from windows import verify_packaged
from candidate import record as record_candidate
from common import REPO, dump, read, seal

VERSION = "0.1.0-control2.1"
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


def finalize(dist: Path) -> None:
    for name in [f"{PREFIX}-setup.exe", f"{PREFIX}-portable.zip", "Cargo.lock",
                 f"Chenova-Oreach-v{VERSION}-source.zip", f"Chenova-Oreach-v{VERSION}-native-sources.zip"]:
        path = dist / name
        if not path.is_file() or path.stat().st_size == 0:
            raise ValueError(f"缺少交付文件：{path}")
    # jpackage 安装引导器可为 x86，应用、JVM 和引擎仍必须是 x64。
    if pe_machine(dist / f"{PREFIX}-setup.exe") not in {0x14C, 0x8664}:
        raise ValueError("安装 EXE 架构不可识别")
    status = read(REPO / 'desktopApp/build/generated/appResources/common/release-media.json')['status']
    metadata = {
        "status": status,
        "media_e2e": "pending-production-app-acceptance",
        "virtual_display": "blocked-signature-device-acceptance",
        "version": VERSION,
        "installerVersion": "0.1.0",
        "platform": "windows-x64",
        "commit": os.environ["GITHUB_SHA"],
        "ref": os.environ["GITHUB_REF"],
        "runUrl": f'https://github.com/{os.environ["GITHUB_REPOSITORY"]}/actions/runs/{os.environ["GITHUB_RUN_ID"]}',
        "run_attempt": os.environ["GITHUB_RUN_ATTEMPT"],
    }
    dump(dist / "build-info.json", metadata)
    record_candidate("windows", dist, status=status)
    if status == 'candidate':
        seal(dist)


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
    options = parser.parse_args()
    if options.command == "image":
        verify_image(options.image)
    elif options.command == "package":
        package(options.image, options.dist)
    else:
        finalize(options.dist)


if __name__ == "__main__":
    main()
