# SPDX-License-Identifier: AGPL-3.0-only
"""只在 CI 临时目录建立独立 crate，保留仓库根 workspace 完整性。"""
import pathlib
import re
import shutil
import sys
import tomllib

native = pathlib.Path(__file__).resolve().parents[1]
engine = native.parents[1]
source = engine / "tunnel"
destination = pathlib.Path(sys.argv[1]).resolve()
if destination.exists():
    raise SystemExit("temporary crate destination must not exist")
shutil.copytree(source, destination)
workspace = tomllib.loads((engine / "Cargo.toml").read_text())["workspace"]["package"]
p = destination / "Cargo.toml"
text = p.read_text()
for key in ("version", "edition", "rust-version", "license"):
    text, count = re.subn(rf"(?m)^{re.escape(key)}\.workspace = true$",
                          f'{key} = "{workspace[key]}"', text)
    if count != 1:
        raise SystemExit(f"expected one inherited package field: {key}")
p.write_text(text + '\n[workspace]\n', encoding="utf-8")
print(destination)
