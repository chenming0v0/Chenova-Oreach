# SPDX-License-Identifier: AGPL-3.0-only
"""仅在云端下载并展开固定 LLVM-MinGW，不依赖 runner 的浮动 GCC。"""
import hashlib
import os
import pathlib
import shutil
import urllib.request
import zipfile

name = "llvm-mingw-20240619-ucrt-x86_64"
sha256 = "810703594a7e3eea03385b5329c7ea3bd65f5e496b44cf1b68c17ff436d265e7"
url = f"https://github.com/mstorsjo/llvm-mingw/releases/download/20240619/{name}.zip"
root = pathlib.Path(os.environ["RUNNER_TEMP"])
archive = root / f"{name}.zip"
with urllib.request.urlopen(url, timeout=120) as response, archive.open("wb") as out:
    shutil.copyfileobj(response, out)
assert hashlib.sha256(archive.read_bytes()).hexdigest() == sha256, "LLVM-MinGW archive checksum mismatch"
with zipfile.ZipFile(archive) as source:
    for entry in source.infolist():
        assert (root / entry.filename).resolve().is_relative_to(root.resolve())
    source.extractall(root)
compiler = root / name / "bin/x86_64-w64-mingw32-clang.exe"
assert compiler.is_file()
# llvm-mingw 分发的运行时许可证同时进入产物。
out = pathlib.Path(__file__).resolve().parents[1] / "dist/licenses/llvm-mingw"
for file in (root / name).rglob("*"):
    if file.is_file() and file.name.lower().startswith(("license", "copying", "notice")):
        target = out / file.relative_to(root / name)
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(file, target)
with open(os.environ["GITHUB_ENV"], "a", encoding="utf-8") as env:
    env.write(f"CC={compiler.as_posix()}\n")
with open(os.environ["GITHUB_PATH"], "a", encoding="utf-8") as path:
    path.write(f"{compiler.parent}\n")
print(f"Verified LLVM-MinGW 20240619: {sha256}")
