# SPDX-License-Identifier: AGPL-3.0-only
"""当已审核的 Ornova 来源与传输依赖锁定漂移时明确失败。"""
from pathlib import Path
import re
import sys
import tomllib
from urllib.parse import urlsplit, parse_qs

ORNOVA_REPOSITORY = "https://github.com/chenming0v0/Chenova-Ornova"
FULL_REVISION = re.compile(r"[0-9a-fA-F]{40}\Z")
REGISTRY_SOURCE = "registry+https://github.com/rust-lang/crates.io-index"
FIXED_TRANSPORT_PACKAGES = {
    # Quinn 与其 UDP/协议栈承载标准 QUIC 的 PMTU 探测路径。
    "quinn": "0.11.12",
    "quinn-proto": "0.11.19",
    "quinn-udp": "0.5.16",
    # rustls/TLS 与既有媒体序列化运行时版本保持固定。
    "rustls": "0.23.46",
    "rustls-webpki": "0.103.17",
    "ring": "0.17.14",
    "serde": "1.0.229",
    "serde_json": "1.0.154",
}


class LockCheckError(ValueError):
    """输入缺项或版本/source 与已审核引擎合同不一致。"""


def _read_toml(path: Path, label: str) -> dict:
    try:
        return tomllib.loads(path.read_text(encoding="utf-8"))
    except (OSError, tomllib.TOMLDecodeError) as error:
        raise LockCheckError(f"无法读取 {label}: {error}") from error


def _normalize_ornova_repository(value: object, label: str) -> str:
    if not isinstance(value, str):
        raise LockCheckError(f"{label} 缺少 Ornova Git 仓库 URL")
    try:
        parsed = urlsplit(value)
        port = parsed.port
    except ValueError as error:
        raise LockCheckError(f"{label} 的 Ornova Git 仓库 URL 无效: {value}") from error
    path = parsed.path.rstrip("/")
    if path.lower().endswith(".git"):
        path = path[:-4]
    if (
        parsed.scheme != "https"
        or parsed.hostname != "github.com"
        or parsed.username is not None
        or parsed.password is not None
        or port is not None
        or parsed.query
        or parsed.fragment
        or path.lower() != "/chenming0v0/chenova-ornova"
    ):
        raise LockCheckError(f"{label} 指向非预期的 Ornova Git 仓库: {value}")
    return ORNOVA_REPOSITORY


def _manifest_ornova_revision(manifest: dict) -> str:
    workspace = manifest.get("workspace")
    dependencies = workspace.get("dependencies") if isinstance(workspace, dict) else None
    dependency = dependencies.get("ornova") if isinstance(dependencies, dict) else None
    if not isinstance(dependency, dict):
        raise LockCheckError("engine/Cargo.toml 缺少 workspace.dependencies.ornova Git 定义")

    _normalize_ornova_repository(dependency.get("git"), "engine/Cargo.toml")
    revision = dependency.get("rev")
    if not isinstance(revision, str) or FULL_REVISION.fullmatch(revision) is None:
        raise LockCheckError("engine/Cargo.toml 的 Ornova rev 必须是完整 40 位 Git SHA")
    return revision.lower()


def _locked_ornova_revision(lock: dict) -> str:
    packages = lock.get("package")
    if not isinstance(packages, list):
        raise LockCheckError("engine/Cargo.lock 缺少 package 列表")
    matches = [package for package in packages if package.get("name") == "ornova"]
    if len(matches) != 1:
        raise LockCheckError(
            f"engine/Cargo.lock 必须且只能有一个 ornova package，实际 {len(matches)} 个"
        )

    source = matches[0].get("source")
    if not isinstance(source, str) or not source.startswith("git+"):
        raise LockCheckError("engine/Cargo.lock 的唯一 ornova package 缺少 Git source")
    source = source[4:]
    source_and_query, separator, precise = source.partition("#")
    if not separator or not precise or "#" in precise:
        raise LockCheckError("engine/Cargo.lock 的 Ornova Git source 缺少唯一 precise revision")
    repository, query_separator, query = source_and_query.partition("?")
    if not query_separator:
        raise LockCheckError("engine/Cargo.lock 的 Ornova Git source 缺少 rev 查询参数")

    _normalize_ornova_repository(repository, "engine/Cargo.lock")
    try:
        parameters = parse_qs(query, keep_blank_values=True, strict_parsing=True)
    except ValueError as error:
        raise LockCheckError("engine/Cargo.lock 的 Ornova Git source 查询参数无效") from error
    revisions = parameters.get("rev", [])
    if set(parameters) != {"rev"} or len(revisions) != 1:
        raise LockCheckError("engine/Cargo.lock 的 Ornova Git source 必须只有一个 rev 参数")
    query_revision = revisions[0]
    if FULL_REVISION.fullmatch(query_revision) is None or FULL_REVISION.fullmatch(precise) is None:
        raise LockCheckError("engine/Cargo.lock 的 Ornova source revision 必须是完整 40 位 Git SHA")
    if query_revision.lower() != precise.lower():
        raise LockCheckError(
            "engine/Cargo.lock 的 Ornova rev 查询值与 precise commit 不一致: "
            f"rev={query_revision}, precise={precise}"
        )
    return precise.lower()


def _check_fixed_transport_packages(packages: list) -> None:
    for name, expected_version in FIXED_TRANSPORT_PACKAGES.items():
        matches = [package for package in packages if package.get("name") == name]
        actual_versions = [package.get("version") for package in matches]
        if len(matches) != 1 or actual_versions != [expected_version]:
            raise LockCheckError(
                f"{name} 必须恰有一个版本 {expected_version} 的 lock 项，"
                f"实际版本列表为 {actual_versions}"
            )
        if matches[0].get("source") != REGISTRY_SOURCE:
            raise LockCheckError(f"{name} 必须来自固定的 crates.io registry source")


def check_lock(manifest_path: Path, lock_path: Path) -> str:
    """校验 manifest/lock 的 Ornova revision 及标准传输依赖，返回锁定 SHA。"""
    manifest = _read_toml(manifest_path, "engine/Cargo.toml")
    lock = _read_toml(lock_path, "engine/Cargo.lock")
    manifest_revision = _manifest_ornova_revision(manifest)
    packages = lock.get("package")
    if not isinstance(packages, list):
        raise LockCheckError("engine/Cargo.lock 缺少 package 列表")
    lock_revision = _locked_ornova_revision(lock)
    if lock_revision != manifest_revision:
        raise LockCheckError(
            "Ornova revision 不一致："
            f"engine/Cargo.toml={manifest_revision}，engine/Cargo.lock={lock_revision}。"
            "请在 GitHub hosted lock-refresh workflow 生成候选 Cargo.lock，审核后再回填；"
            "正式 --locked CI 应在同步前失败。"
        )
    _check_fixed_transport_packages(packages)
    return lock_revision


def main() -> int:
    engine = Path(__file__).resolve().parents[1]
    try:
        revision = check_lock(engine / "Cargo.toml", engine / "Cargo.lock")
    except LockCheckError as error:
        print(f"引擎传输 lock 检查失败：{error}", file=sys.stderr)
        return 1
    print(f"引擎传输 lock 一致：Ornova {revision}；Quinn/rustls 固定版本和 PMTU 栈版本通过")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
