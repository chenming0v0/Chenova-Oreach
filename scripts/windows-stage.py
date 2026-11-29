# SPDX-License-Identifier: AGPL-3.0-only
"""为 Windows 发行准备同次构建的 DLL、绑定契约、许可和源码。"""

import argparse
import json
import re
import shutil
import struct
import zipfile
from pathlib import Path


def verify_pe(path: Path, machine: int = 0x8664) -> None:
    with path.open("rb") as stream:
        if stream.read(2) != b"MZ":
            raise ValueError(f"不是 PE 文件：{path}")
        stream.seek(0x3C)
        offset = struct.unpack("<I", stream.read(4))[0]
        stream.seek(offset)
        if stream.read(4) != b"PE\0\0" or struct.unpack("<H", stream.read(2))[0] != machine:
            raise ValueError(f"PE 架构不匹配：{path}")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--metadata", type=Path, required=True)
    options = parser.parse_args()
    root = Path(__file__).resolve().parents[1]
    module = root / "desktopApp"
    dll = root / "engine/target/x86_64-pc-windows-msvc/release/oreach_engine.dll"
    verify_pe(dll)
    bindings = list((module / "build/generated/uniffi/kotlin").rglob("*.kt"))
    text = "\n".join(path.read_text(encoding="utf-8") for path in bindings)
    required = [
        r"package io\.github\.chenming0v0\.oreach\.ffi",
        r'findLibraryName\(componentName = "oreach_engine"\)',
        r"class `?Engine`?\s*:",
        r"fun `?request`?\(",
        r"fun `?shutdown`?\(",
    ]
    if not all(re.search(pattern, text) for pattern in required):
        raise ValueError("生成 Kotlin 不符合固定包名、namespace 或 Engine 接口；禁止回退加载。")
    resources = module / "build/generated/appResources"
    native = resources / "windows-x64/native"
    native.mkdir(parents=True, exist_ok=True)
    shutil.copy2(dll, native / dll.name)
    licenses = resources / "common/licenses"
    licenses.mkdir(parents=True, exist_ok=True)
    shutil.copy2(root / "LICENSE", licenses / "AGPL-3.0.txt")
    shutil.copy2(module / "distribution/NOTICE.txt", resources / "common/NOTICE.txt")
    metadata = json.loads(options.metadata.read_text(encoding="utf-8-sig"))
    inventory = []
    dist = root / "dist"
    dist.mkdir(exist_ok=True)
    source_archive = dist / "Chenova-Oreach-v0.1.0-control2.1-native-sources.zip"
    with zipfile.ZipFile(source_archive, "w", zipfile.ZIP_DEFLATED, strict_timestamps=False) as archive:
        for package in metadata["packages"]:
            source = Path(package["manifest_path"]).parent
            name = f'{package["name"]}-{package["version"]}'
            inventory.append({key: package.get(key) for key in ("name", "version", "source", "license", "license_file", "repository")})
            for path in sorted(source.rglob("*")):
                relative = path.relative_to(source)
                if not path.is_file() or any(part in {".git", "target"} for part in relative.parts):
                    continue
                archive.write(path, f"{name}/{relative.as_posix()}")
                if path.name.lower().startswith(("license", "licence", "copying", "notice", "copyright")) or str(relative) == package.get("license_file"):
                    destination = licenses / "rust" / name / relative
                    destination.parent.mkdir(parents=True, exist_ok=True)
                    shutil.copy2(path, destination)
        archive.write(root / "engine/Cargo.lock", "Cargo.lock")
    (licenses / "rust-dependencies.json").write_text(json.dumps(inventory, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    shutil.copy2(root / "engine/Cargo.lock", dist / "Cargo.lock")
    print(f"已暂存 x64 DLL、{len(bindings)} 个绑定文件和 {len(inventory)} 个原生依赖的源码/许可。")


if __name__ == "__main__":
    main()
