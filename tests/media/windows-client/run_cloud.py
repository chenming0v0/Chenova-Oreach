# SPDX-License-Identifier: AGPL-3.0-only
"""仅在主代理安排的真实 GitHub Windows runner 中构建/运行。"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
from stage_runtime import stage_runtime


def run(command, *, cwd=None):
    print("+", subprocess.list2cmdline([str(x) for x in command]), flush=True)
    subprocess.run([str(x) for x in command], cwd=cwd, check=True)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--build", required=True, type=Path)
    parser.add_argument("--prefix", required=True, type=Path)
    parser.add_argument("--ffmpeg", type=Path)
    parser.add_argument("--ffprobe", type=Path)
    parser.add_argument("--runtime-bin", type=Path, action="append", default=[])
    parser.add_argument("--audio", action="store_true")
    parser.add_argument("--hardware", action="store_true")
    parser.add_argument("--build-only", action="store_true")
    args = parser.parse_args()
    if os.name != "nt" or os.environ.get("GITHUB_ACTIONS") != "true" or os.environ.get("COMPUTERNAME", "").lower() == "hei1491":
        raise SystemExit("仅允许真正 GitHub Windows runner；禁止本机或把 hei1491 注册为 runner")
    root = Path(__file__).resolve().parents[3]
    build = args.build.resolve()
    prefix = args.prefix.resolve()
    # 云端依赖准备 owner 按 upstreams.lock.json 构建后提供 prefix，脚本不改锁或顶层构建。
    os.environ["PKG_CONFIG_PATH"] = str(prefix / "lib/pkgconfig") + os.pathsep + os.environ.get("PKG_CONFIG_PATH", "")
    os.environ["PATH"] = str(prefix / "bin") + os.pathsep + os.environ["PATH"]
    run(["cmake", "-S", root / "tests/media/windows-client", "-B", build, "-G", "Ninja",
         "-DCMAKE_BUILD_TYPE=Release", f"-DCMAKE_PREFIX_PATH={prefix}"])
    run(["cmake", "--build", build, "--parallel", "2"])
    stage = build / "中文 空格媒体验证"
    stage.mkdir(parents=True, exist_ok=True)
    for path in list(build.rglob("*.exe")) + list(build.rglob("oreach_windows_media.dll")):
        if stage not in path.parents:
            shutil.copy2(path, stage / path.name)
    for path in (prefix / "bin").glob("*.dll"):
        shutil.copy2(path, stage / path.name)
    ffmpeg = args.ffmpeg.resolve() if args.ffmpeg else prefix / "bin/ffmpeg.exe"
    ffprobe = args.ffprobe.resolve() if args.ffprobe else ffmpeg.with_name("ffprobe.exe")
    for tool, name in ((ffmpeg, "ffmpeg.exe"), (ffprobe, "ffprobe.exe")):
        if not tool.is_file():
            raise SystemExit(f"需要配套固定 FFmpeg/ffprobe 云端夹具工具：{tool}")
        shutil.copy2(tool, stage / name)
    toolchain_bin = Path(shutil.which("g++") or "").resolve().parent
    stage_runtime(stage, [prefix / "bin", toolchain_bin] + [p.resolve() for p in args.runtime_bin])
    if args.build_only:
        return
    fixture = stage / "fixture.h264"
    # FFmpeg CLI 的媒体路径参数使用 ASCII；原有两轮内容与门槛保持不变。
    run([ffmpeg, "-hide_banner", "-y", "-f", "lavfi", "-i", "testsrc2=size=1280x720:rate=30", "-t", "30",
         "-c:v", "libx264", "-preset", "ultrafast", "-tune", "zerolatency", "-g", "60", "-bf", "0", "-pix_fmt", "yuv420p",
         "-colorspace", "bt709", "-f", "h264", fixture.name], cwd=stage)
    # 隔离原依赖目录，验证重定位后的原生程序能独立加载同目录 DLL。
    os.environ["PATH"] = os.pathsep.join([str(stage), str(Path(os.environ["SystemRoot"]) / "System32"), os.environ["SystemRoot"]])
    run([stage / "abi_loader.exe", stage / "oreach_windows_media.dll"])
    output = stage / "evidence"
    run([stage / "renderer_smoke.exe", fixture, output,
         "hardware" if args.hardware else "software", "audio" if args.audio else "muted"])
    run([sys.executable, Path(__file__).with_name("verify_evidence.py"), "--smoke", output])
    inventory = {
        "kind": "windows_sink_cloud_regression",
        "source_sha": os.environ.get("GITHUB_SHA"),
        "runner_name": os.environ.get("RUNNER_NAME"),
        "lock_sha256": hashlib.sha256((root / "third_party/media/upstreams.lock.json").read_bytes()).hexdigest(),
        "hardware_requested": args.hardware,
        "audio_requested": args.audio,
        "files": {str(p.relative_to(stage)): hashlib.sha256(p.read_bytes()).hexdigest()
                  for p in output.rglob("*") if p.is_file()},
    }
    (output / "inventory.json").write_text(json.dumps(inventory, ensure_ascii=False, indent=2), encoding="utf-8")


if __name__ == "__main__":
    main()
