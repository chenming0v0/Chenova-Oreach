# SPDX-License-Identifier: AGPL-3.0-only
"""核对云端完整构建目录，再生成保留隐藏文件的发布归档。"""
import argparse
import hashlib
import os
import shutil
import zipfile
from pathlib import Path


def digest(path):
    with path.open("rb") as source:
        return hashlib.file_digest(source, "sha256").hexdigest()


def package(dist, output, name, assets):
    dist, output = dist.resolve(), output.resolve()
    if output == dist or dist in output.parents:
        raise ValueError("发布归档必须放在构建目录之外")
    expected = {}
    for line in (dist / "SHA256SUMS").read_text(encoding="utf-8").splitlines():
        value, member = line.split("  ", 1)
        if member in expected:
            raise ValueError(f"构建清单存在重复项：{member}")
        expected[member] = value
    files = sorted(path for path in dist.rglob("*") if path.is_file())
    actual = {path.relative_to(dist).as_posix(): digest(path)
              for path in files if path != dist / "SHA256SUMS"}
    if not actual or expected != actual:
        raise ValueError("原始构建清单与完整目录不一致，拒绝封装")
    for asset in assets:
        if Path(asset).name != asset or asset not in actual:
            raise ValueError(f"发布资产缺失或文件名无效：{asset}")
    output.mkdir(parents=True, exist_ok=True)
    archive_path = output / name
    if archive_path.exists():
        raise ValueError("目标归档已存在，使用新的发布目录")
    with zipfile.ZipFile(archive_path, "w", zipfile.ZIP_DEFLATED, compresslevel=6) as archive:
        for path in files:
            archive.write(path, path.relative_to(dist).as_posix())
    with zipfile.ZipFile(archive_path) as archive:
        if archive.testzip() is not None:
            raise ValueError("发布归档 CRC 校验失败")
        for member, expected_hash in actual.items():
            with archive.open(member) as source:
                if hashlib.file_digest(source, "sha256").hexdigest() != expected_hash:
                    raise ValueError(f"发布归档内容不一致：{member}")
    for asset in assets:
        target = output / asset
        if target.exists():
            raise ValueError(f"发布资产目标已存在：{asset}")
        shutil.copyfile(dist / asset, target)
    print(f"完整归档包含 {len(files)} 个文件，另保留 {len(assets)} 个独立发布资产。")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("dist", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--name", required=True)
    parser.add_argument("--asset", action="append", default=[])
    args = parser.parse_args()
    if os.environ.get("CI") != "true":
        raise SystemExit("实际发布归档仅在云端 CI 生成。")
    if Path(args.name).name != args.name or not args.name.endswith(".zip"):
        raise SystemExit("归档名必须是平铺 ZIP 文件名。")
    package(args.dist, args.output, args.name, args.asset)
