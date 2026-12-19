# SPDX-License-Identifier: AGPL-3.0-only
"""不编译：检查源码编码、配置、跨平台包名及 Python 语法。"""
import ast
from pathlib import Path
import sys
import tomllib

ROOT = Path(__file__).resolve().parents[2]
ENGINE = ROOT / "engine"
sys.path.insert(0, str(ROOT / "scripts/media"))
from vendor_sources import verify_vendor_sources


def main():
    # TS 构建目录包含解压后的第三方依赖和二进制文件。
    files = []
    for directory, subdirs, names in ENGINE.walk():
        subdirs[:] = [name for name in subdirs if name not in {"target", "__pycache__"}]
        if directory == ENGINE / "native/tsnet" and "build" in subdirs:
            subdirs.remove("build")
        files.extend(directory / name for name in names)
    files += [ROOT / "rust-toolchain.toml", ROOT / ".github/workflows/engine-control.yml"]
    # vendor 源码和二进制 shader 核对文件大小，自有文件继续检查文本规范。
    vendor = verify_vendor_sources(ROOT)["files"]
    for path in files:
        if path.relative_to(ROOT).as_posix() in vendor:
            continue
        data = path.read_bytes()
        assert b"\r" not in data, f"CRLF: {path}"
        text = data.decode("utf-8")
        assert not text.startswith("\ufeff"), f"BOM: {path}"
        if path.suffix in {".rs", ".py"}:
            assert "SPDX-License-Identifier: AGPL-3.0-only" in text.splitlines()[0], path
        if path.suffix == ".toml":
            tomllib.loads(text)
        if path.suffix == ".py":
            ast.parse(text, filename=str(path))
    manifest = tomllib.loads((ENGINE / "Cargo.toml").read_text(encoding="utf-8"))
    assert manifest["workspace"]["package"]["version"] == "0.2.0-control2.1"
    for member in manifest["workspace"]["members"]:
        assert (ENGINE / member / "Cargo.toml").is_file()
    for platform in ["desktop", "android"]:
        config = tomllib.loads((ENGINE / "ffi" / f"uniffi-{platform}.toml").read_text(encoding="utf-8"))["defaults"]["bindings"]["kotlin"]
        assert config["package_name"] == "io.github.chenming0v0.oreach.ffi"
        assert config["cdylib_name"] == "oreach_engine"
        assert config["android"] == (platform == "android")
        if platform == "android":
            assert config["java_8_compatible"] is True
    print(f"静态检查通过: {len(files)} 个文件，UTF-8/LF、TOML、Python AST、绑定配置一致")


if __name__ == "__main__":
    main()
