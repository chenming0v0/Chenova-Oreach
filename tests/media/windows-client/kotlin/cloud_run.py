# SPDX-License-Identifier: AGPL-3.0-only
"""仅在真正GitHub-hosted环境编译和执行正式Kotlin输入回归。"""
from __future__ import annotations

import argparse
import json
import os
import platform
import shutil
import subprocess
import time
from pathlib import Path

from input_evidence import (MODULE, digest, expected_sources, git, require, source_records,
                            verify_log, verify_manifests, verify_xml)


def save(path: Path, value: object) -> None:
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


def command(root: Path, output: Path, name: str, args: list[str], records: list[dict]) -> tuple[int, str]:
    started = time.time()
    with (output / f"{name}.log").open("w", encoding="utf-8") as log:
        print("执行：" + " ".join(args), flush=True)
        with subprocess.Popen(args, cwd=root, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                              text=True, encoding="utf-8", errors="replace") as process:
            for line in process.stdout:
                print(line, end="", flush=True)
                log.write(line)
                log.flush()
        records.append({"name": name, "argv": args, "cwd": str(root), "exit_code": process.returncode,
                        "started_unix": started, "ended_unix": time.time(), "log": f"{name}.log"})
    save(output / "commands.json", records)
    return process.returncode, (output / f"{name}.log").read_text(encoding="utf-8")


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    require(os.environ.get("GITHUB_ACTIONS") == "true" and
            os.environ.get("RUNNER_ENVIRONMENT") == "github-hosted", "只能在真正GitHub-hosted runner执行")
    require(platform.system() == "Linux" and bool(os.environ.get("DISPLAY")), "需要Linux与真实Xvfb显示环境")
    root = Path(__file__).resolve().parents[4]
    output = args.output.resolve()
    output.mkdir(parents=True, exist_ok=False)
    result = {"status": "failed", "source_sha": os.environ["GITHUB_SHA"],
              "repository": os.environ["GITHUB_REPOSITORY"], "run_id": os.environ["GITHUB_RUN_ID"],
              "run_attempt": os.environ["GITHUB_RUN_ATTEMPT"],
              "runner": {key: os.environ.get(key) for key in
                         ("RUNNER_ENVIRONMENT", "RUNNER_OS", "RUNNER_ARCH", "RUNNER_NAME", "ImageOS", "ImageVersion", "DISPLAY")},
              "scope": "正式Kotlin队列和Mapper回归；实际平台媒体另验"}
    commands = []
    try:
        require(git(root, "rev-parse", "HEAD") == result["source_sha"], "checkout与本次run源码不一致")
        sources = expected_sources(root)
        records = source_records(root, sources)
        save(output / "source-records.json", records)
        save(output / "expected-sources.json", sources)
        build = (root / MODULE / "build.gradle.kts").read_text(encoding="utf-8")
        require('kotlin("jvm") version "2.4.21"' in build and
                'id("org.jetbrains.kotlin.plugin.compose") version "2.4.21"' in build and
                'id("org.jetbrains.compose") version "1.12.2"' in build and 'jvmToolchain(21)' in build,
                "固定Kotlin/Compose/JDK声明不一致")
        rc, java = command(root, output, "java-version", ["java", "-version"], commands)
        require(rc == 0 and 'version "21.' in java, "实际JDK不是21")
        rc, version = command(root, output, "gradle-version",
                              ["bash", "./gradlew", "--no-daemon", "--console=plain", "--version"], commands)
        require(rc == 0 and "\nGradle 9.7.0\n" in version, "实际Gradle不是9.7.0")
        rc, log = command(root, output, "gradle-test", [
            "bash", "./gradlew", "--no-daemon", "--console=plain", "--stacktrace",
            "--no-build-cache", "--no-configuration-cache", "--rerun-tasks",
            "-Dorg.gradle.jvmargs=-Xmx3g -Dfile.encoding=UTF-8",
            "-Pkotlin.compiler.execution.strategy=in-process",
            "-p", MODULE.as_posix(), "clean", "test",
        ], commands)
        verify_log(log, rc)
        verify_manifests(root / MODULE / "build/input-source-manifest", sources)
        methods = verify_xml(root / MODULE / "build/test-results/test")
        require(source_records(root, sources) == records, "运行期间源码发生变化")
        result.update(status="passed", methods=methods, tests=len(methods), failures=0, errors=0, skipped=0,
                      versions={"kotlin": "2.4.21", "compose": "1.12.2", "jdk": "21", "gradle": "9.7.0"})
    except Exception as error:
        result["error"] = f"{type(error).__name__}: {error}"
        print(result["error"], flush=True)
    finally:
        # 失败日志和已生成的真实XML同样保留，不以重跑覆盖首次失败。
        for relative in ("input-source-manifest", "test-results", "reports/tests"):
            source = root / MODULE / "build" / relative
            if source.exists():
                shutil.copytree(source, output / relative)
        save(output / "result.json", result)
        save(output / "files.json", [
            {"path": path.relative_to(output).as_posix(), "bytes": path.stat().st_size, "sha256": digest(path)}
            for path in sorted(output.rglob("*")) if path.is_file()
        ])
    print(json.dumps(result, ensure_ascii=False), flush=True)
    return 0 if result["status"] == "passed" else 1


if __name__ == "__main__":
    raise SystemExit(main())
