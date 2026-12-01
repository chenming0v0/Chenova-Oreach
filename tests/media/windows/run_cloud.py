# SPDX-License-Identifier: GPL-3.0-only
"""由主流程在 GitHub hosted Windows runner 执行的 SDL/Opus 音量验收。"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys


def run(command, *, cwd=None):
    print("+", subprocess.list2cmdline([str(part) for part in command]), flush=True)
    subprocess.run([str(part) for part in command], cwd=cwd, check=True)


def require_hosted_windows():
    if (os.name != "nt" or os.environ.get("GITHUB_ACTIONS") != "true"
            or os.environ.get("RUNNER_ENVIRONMENT") != "github-hosted"
            or os.environ.get("COMPUTERNAME", "").lower() == "hei1491"):
        raise SystemExit("媒体验收只允许 GitHub hosted Windows runner")


def main():
    require_hosted_windows()
    parser = argparse.ArgumentParser()
    parser.add_argument("--build", required=True, type=Path)
    parser.add_argument("--prefix", required=True, type=Path)
    parser.add_argument("--runtime-bin", type=Path, action="append", default=[])
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()

    root = Path(__file__).resolve().parents[3]
    build = args.build.resolve()
    prefix = args.prefix.resolve()
    output = args.output.resolve()
    output.mkdir(parents=True, exist_ok=True)
    os.environ["PKG_CONFIG_PATH"] = str(prefix / "lib/pkgconfig") + os.pathsep + os.environ.get("PKG_CONFIG_PATH", "")
    os.environ["PATH"] = str(prefix / "bin") + os.pathsep + os.environ["PATH"]

    run(["cmake", "-S", root / "tests/media/windows", "-B", build, "-G", "Ninja",
         "-DCMAKE_BUILD_TYPE=Release", f"-DCMAKE_PREFIX_PATH={prefix}"])
    run(["cmake", "--build", build, "--parallel", "2"])

    stage = build / "audio-volume-cloud"
    stage.mkdir(parents=True, exist_ok=True)
    media_dll = next(build.rglob("oreach_windows_media.dll"), None)
    harness = next(build.rglob("audio_volume_smoke.exe"), None)
    if media_dll is None or harness is None:
        raise SystemExit("cloud build did not produce the Windows media DLL and volume harness")
    shutil.copy2(media_dll, stage / media_dll.name)
    shutil.copy2(harness, stage / harness.name)
    for runtime in [prefix / "bin", *[value.resolve() for value in args.runtime_bin]]:
        if runtime.is_dir():
            for dll in runtime.glob("*.dll"):
                destination = stage / dll.name
                if not destination.exists():
                    shutil.copy2(dll, destination)

    system_root = os.environ.get("SystemRoot") or os.environ.get("SYSTEMROOT") or r"C:\Windows"
    msys_bin = Path(sys.executable).resolve().parent
    os.environ["PATH"] = os.pathsep.join([
        str(stage), str(Path(system_root) / "System32"), system_root,
        str(msys_bin), str(prefix / "bin"),
    ])
    test_evidence = output / "audio-volume-native.json"
    run([stage / "audio_volume_smoke.exe", stage / media_dll.name, test_evidence], cwd=stage)
    inventory = {
        "kind": "windows_audio_volume_and_zero_flush",
        "status": "passed",
        "source_sha": os.environ.get("GITHUB_SHA"),
        "run_id": os.environ.get("GITHUB_RUN_ID"),
        "run_attempt": os.environ.get("GITHUB_RUN_ATTEMPT"),
        "runner_environment": os.environ.get("RUNNER_ENVIRONMENT"),
        "computer_name": os.environ.get("COMPUTERNAME"),
        "files": {path.name: hashlib.sha256(path.read_bytes()).hexdigest()
                  for path in sorted(output.rglob("*")) if path.is_file()},
    }
    (output / "volume-evidence.json").write_text(json.dumps(inventory, indent=2), encoding="utf-8")


if __name__ == "__main__":
    main()
