# SPDX-License-Identifier: AGPL-3.0-only
"""生成保留隐藏文件的发布归档和独立分发资产。"""
import argparse
import os
import shutil
import zipfile
from pathlib import Path


def package(dist, output, name, assets):
    dist, output = dist.resolve(), output.resolve()
    if output == dist or dist in output.parents:
        raise ValueError("发布归档必须放在构建目录之外")
    files = sorted(path for path in dist.rglob("*") if path.is_file())
    if not files:
        raise ValueError("发布目录没有可打包文件")
    for asset in assets:
        if Path(asset).name != asset or not (dist / asset).is_file():
            raise ValueError(f"发布资产缺失或文件名无效：{asset}")
    output.mkdir(parents=True, exist_ok=True)
    archive_path = output / name
    if archive_path.exists():
        raise ValueError("目标归档已存在，使用新的发布目录")
    with zipfile.ZipFile(archive_path, "w", zipfile.ZIP_DEFLATED, compresslevel=6) as archive:
        for path in files:
            archive.write(path, path.relative_to(dist).as_posix())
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
