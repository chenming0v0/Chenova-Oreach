# SPDX-License-Identifier: AGPL-3.0-only
"""不编译项目，检查本任务跨语言契约、换行和工作流边界。"""
import ast
import json
import pathlib
import re
import sys
import tomllib

native = pathlib.Path(__file__).resolve().parents[1]
engine = native.parents[1]
workspace = engine.parent
checks = []
for folder in (native, engine / "tunnel"):
    for path in folder.rglob("*"):
        if not path.is_file() or any(part in path.parts for part in ("dist", "build", "target", "__pycache__")):
            continue
        data = path.read_bytes()
        assert b"\r\n" not in data, f"CRLF: {path}"
        if path.suffix in (".rs", ".go", ".py", ".md", ".toml", ".h"):
            text = data.decode("utf-8")
            assert all(line == line.rstrip() for line in text.splitlines()), f"trailing whitespace: {path}"
        if path.suffix == ".py": ast.parse(data, filename=str(path))
checks.append("LF/UTF-8/Python AST")
manifest = tomllib.loads((engine / "tunnel/Cargo.toml").read_text())
assert "workspace" not in manifest, "nested workspace breaks engine workspace"
assert manifest["test"][0]["required-features"] == ["native-tests"]
for dependency in manifest["dependencies"].values():
    version = dependency if isinstance(dependency, str) else dependency["version"]
    assert version.startswith("="), "Rust direct dependency must be exact"
checks.append("Cargo workspace compatibility and exact versions")
header = (native / "include/oreach_tsnet.h").read_text()
main = (native / "main.go").read_text()
exports = set(re.findall(r"//export (\w+)", main))
assert exports == set(re.findall(r"\b(oreach_tsnet_\w+)\(", header))
for symbol in exports:
    assert symbol in (engine / "tunnel/src/native.rs").read_text()
assert "//go:build ts_omit_logtail" in main
checks.append("C/Go/Rust symbol parity and logtail build gate")
io = (native / "internal/bridge/io.go").read_text()
assert "dialer.NetstackDialTCP" in io and "dialer.NetstackDialUDP" in io
assert "n.server.Dial(" not in io
assert "net.Dial(" not in io and "net.Listen(" not in io
assert "n.server.ListenPacket" in io
checks.append("official netstack-only socket paths")
workflow = workspace / ".github/workflows/tunnel-control.yml"
if workflow.exists():
    text = workflow.read_text()
    assert "contents: read" in text and "contents: write" not in text
    entry = (workflow.parent / "shared-ui-control.yml").read_text(encoding="utf-8")
    assert 'test "$HEAD" = dev' in entry and 'test "$SOURCE_REPO" = "$REPO"' in entry
    assert 'tunnel:\n    needs: branch-policy' in entry and 'uses: ./.github/workflows/tunnel-control.yml' in entry
    assert "-tags=ts_omit_logtail" in text
    assert "--features native-tests" in text
    for action in re.findall(r"uses: (\S+)", text):
        assert re.fullmatch(r"[^@]+@[a-f0-9]{40}", action), action
    checks.append("workflow branch/read permission/pinned actions")
print(json.dumps({"status": "passed", "checks": checks, "compiled": False}, ensure_ascii=False, indent=2))
