# SPDX-License-Identifier: AGPL-3.0-only
"""归档原生库、源代码、固定依赖的许可与校验值；仅在云端调用。"""
import hashlib
import json
import pathlib
import shutil
import subprocess
import sys
import tarfile

root = pathlib.Path(__file__).resolve().parents[1]
out = pathlib.Path(sys.argv[1]).resolve()
out.mkdir(parents=True, exist_ok=True)
shutil.copytree(root / "licenses", out / "licenses", dirs_exist_ok=True)
shutil.copy2(root / "include/oreach_tsnet.h", out / "oreach_tsnet.h")
shutil.copy2(root / "NOTICE.md", out / "NOTICE.md")
raw = subprocess.check_output(["go", "list", "-mod=readonly", "-m", "-json", "all"], cwd=root, text=True)
decoder, pos, modules = json.JSONDecoder(), 0, []
while pos < len(raw):
    while pos < len(raw) and raw[pos].isspace(): pos += 1
    if pos == len(raw): break
    module, pos = decoder.raw_decode(raw, pos)
    modules.append({k: module[k] for k in ("Path", "Version", "Sum", "GoModSum") if k in module})
    if module.get("Main"): continue
    source = pathlib.Path(module.get("Dir", ""))
    if not module.get("Dir"): continue
    name = module["Path"].replace("/", "_") + "@" + module["Version"]
    for file in source.iterdir():
        if file.is_file() and file.name.lower().startswith(("license", "copying", "notice", "patents")):
            target = out / "licenses" / name / file.name
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(file, target)
(out / "modules.json").write_text(json.dumps(modules, indent=2), encoding="utf-8")
if len(sys.argv) > 2:
    rust_manifest = pathlib.Path(sys.argv[2]).resolve() / "Cargo.toml"
    metadata = json.loads(subprocess.check_output([
        "cargo", "+1.100.1", "metadata", "--locked", "--format-version", "1",
        "--manifest-path", str(rust_manifest)
    ], text=True))
    rust_modules = []
    for package in metadata["packages"]:
        rust_modules.append({k: package[k] for k in ("name", "version", "license", "source")})
        package_root = pathlib.Path(package["manifest_path"]).parent
        for file in package_root.iterdir():
            if file.is_file() and file.name.lower().startswith(("license", "copying", "notice")):
                target = out / "licenses" / (package["name"] + "@" + package["version"]) / file.name
                target.parent.mkdir(parents=True, exist_ok=True)
                shutil.copy2(file, target)
    (out / "rust-modules.json").write_text(json.dumps(rust_modules, indent=2), encoding="utf-8")
with tarfile.open(out / "tunnel-source.tar.gz", "w:gz") as archive:
    for folder in (root, root.parents[1] / "tunnel"):
        for file in folder.rglob("*"):
            if file.is_file() and not any(x in file.parts for x in ("dist", "target", "__pycache__")):
                archive.add(file, arcname=str(file.relative_to(root.parents[1])), recursive=False)
checksums = []
for file in sorted(out.rglob("*")):
    if file.is_file() and file.name != "SHA256SUMS":
        checksums.append(f"{hashlib.sha256(file.read_bytes()).hexdigest()}  {file.relative_to(out).as_posix()}")
(out / "SHA256SUMS").write_text("\n".join(checksums) + "\n", encoding="utf-8")
