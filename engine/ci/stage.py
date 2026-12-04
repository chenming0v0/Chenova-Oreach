# SPDX-License-Identifier: AGPL-3.0-only
"""汇总本次 CI 的真实库、绑定、锁文件、许可和构建来源。"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import tarfile
import tomllib


ROOT = Path(__file__).resolve().parents[2]
ENGINE = ROOT / "engine"
VERSION = "0.2.0-control2.1"


def copy(source, destination):
    if not source.is_file() or source.stat().st_size == 0:
        raise RuntimeError(f"缺少必需产物: {source.name}")
    destination.parent.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(source, destination)


def run():
    parser = argparse.ArgumentParser()
    parser.add_argument("--platform", choices=["linux-x64", "windows-x64", "android-arm64"], required=True)
    parser.add_argument("--library", type=Path, required=True)
    parser.add_argument("--bindings", type=Path, required=True)
    parser.add_argument("--metadata", type=Path, required=True)
    args = parser.parse_args()
    dist = ROOT / "dist" / args.platform
    dist.mkdir(parents=True, exist_ok=True)
    copy(args.library, dist / "native" / args.library.name)
    binding_files = list(args.bindings.rglob("*.kt"))
    if not binding_files:
        raise RuntimeError("没有生成 Kotlin 绑定")
    for path in binding_files:
        text = path.read_text(encoding="utf-8")
        if "package io.github.chenming0v0.oreach.ffi" not in text or "oreach_engine" not in text:
            raise RuntimeError("Kotlin 包名或库名与合同不一致")
        copy(path, dist / "bindings" / path.relative_to(args.bindings))
    for source, target in [(ENGINE / "Cargo.lock", dist / "Cargo.lock"),
                           (ROOT / "LICENSE", dist / "licenses" / "AGPL-3.0.txt"),
                           (ENGINE / "NOTICE.md", dist / "NOTICE.md"),
                           (ENGINE / "README.md", dist / "README.md")]:
        copy(source, target)
    metadata = json.loads(args.metadata.read_text(encoding="utf-8"))
    packages = []
    with tarfile.open(dist / "dependency-sources.tar.gz", "w:gz") as archive:
        for package in sorted(metadata["packages"], key=lambda item: item["id"]):
            if not package.get("source"):
                continue
            label = f'{package["name"]}-{package["version"]}'
            source = Path(package["manifest_path"]).parent
            if package["source"].startswith("git+") and (source.parent / "Cargo.toml").is_file():
                parent_manifest = tomllib.loads((source.parent / "Cargo.toml").read_text(encoding="utf-8"))
                if "workspace" in parent_manifest:
                    source = source.parent
            packages.append({key: package.get(key) for key in ["name", "version", "source", "license", "repository"]})
            # Cargo 已解析的准确依赖源码随包保留，包含原有版权和许可证。
            archive.add(source, arcname=label, filter=lambda info: None if any(v in {".git", "target"} for v in Path(info.name).parts) else info)
            candidates = list(source.glob("LICENSE*")) + list(source.glob("COPYING*")) + list(source.glob("NOTICE*"))
            if package.get("license_file"):
                candidates.append(source / package["license_file"])
            for path in candidates:
                if path.is_file():
                    copy(path, dist / "licenses" / label / path.name)
    (dist / "DEPENDENCIES.json").write_text(json.dumps(packages, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    with tarfile.open(dist / "engine-source.tar.gz", "w:gz") as archive:
        for path in sorted(ENGINE.rglob("*")):
            relative = path.relative_to(ENGINE)
            if path.is_file() and not any(v in {"target", "__pycache__"} for v in relative.parts):
                archive.add(path, arcname="engine/" + relative.as_posix())
        archive.add(ROOT / "LICENSE", arcname="LICENSE")
        archive.add(ROOT / "rust-toolchain.toml", arcname="rust-toolchain.toml")
        archive.add(ROOT / ".github/workflows/engine-control2.yml", arcname=".github/workflows/engine-control2.yml")
    lock = tomllib.loads((ENGINE / "Cargo.lock").read_text(encoding="utf-8"))
    ornova = [p for p in lock["package"] if p["name"] == "ornova"]
    if len(ornova) != 1 or "#" not in ornova[0].get("source", ""):
        raise RuntimeError("Cargo.lock 缺少可追溯的 Ornova commit")
    build = {"version": VERSION, "protocol": "ornova/0.2", "transport": "quic-v1", "platform": args.platform, "rust": "1.100.1", "uniffi": "0.33.0",
             "oreach_commit": os.environ["GITHUB_SHA"], "ornova_source": ornova[0]["source"],
             "run_id": os.environ["GITHUB_RUN_ID"], "run_attempt": os.environ["GITHUB_RUN_ATTEMPT"],
             "capabilities": {"direct_udp": True, "backend_api": True, "stun": False, "tailscale": False,
                              "media_host": False, "media_client": False},
             "validation": "native build; host integration and generated FFI smoke in dependent host jobs"}
    (dist / "BUILD.json").write_text(json.dumps(build, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    entries = []
    for path in sorted(dist.rglob("*")):
        if path.is_file() and path.name != "SHA256SUMS":
            with path.open("rb") as stream:
                digest = hashlib.file_digest(stream, "sha256").hexdigest()
            entries.append(f"{digest}  {path.relative_to(dist).as_posix()}")
    (dist / "SHA256SUMS").write_text("\n".join(entries) + "\n", encoding="utf-8")
    print(f"产物已收集: {args.platform}, {len(entries)} 个文件")


if __name__ == "__main__":
    run()
