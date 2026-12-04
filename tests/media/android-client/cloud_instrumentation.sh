#!/usr/bin/env bash
# SPDX-License-Identifier: AGPL-3.0-only
set -euo pipefail
if [[ "${GITHUB_ACTIONS:-}" != true || "${COMPUTERNAME:-}" == HEI1491 || "${HOSTNAME:-}" == hei1491 ]]; then
    echo '仅在真正云端已启动的 AVD/设备 runner 执行。' >&2
    exit 2
fi
: "${ANDROID_SERIAL:?指定云端 emulator 或设备序列号}"
: "${MEDIA_APP_APK:?指定已集成的 debug 应用 APK}"
: "${MEDIA_TEST_APK:?指定已集成的 androidTest APK}"
media_package=io.github.chenming0v0.oreach.control2.debug
media_test_package=${media_package}.test
media_evidence=${MEDIA_EVIDENCE:-build/media-evidence/android-client}
device_evidence="$media_evidence/device-media-evidence"
mkdir -p "$media_evidence"

# 每条 adb 命令分别留存 stdout/stderr，收集阶段不能改变 instrumentation 结果。
for file in \
    install-app.stdout.txt install-app.stderr.txt \
    install-test.stdout.txt install-test.stderr.txt \
    logcat-clear.stdout.txt logcat-clear.stderr.txt \
    instrumentation.stdout.txt instrumentation.stderr.txt instrumentation.txt \
    logcat.txt logcat.stderr.txt \
    media-evidence-pull.stdout.txt media-evidence-pull.stderr.txt; do
    : > "$media_evidence/$file"
done

set +e
adb install -r "$MEDIA_APP_APK" > "$media_evidence/install-app.stdout.txt" 2> "$media_evidence/install-app.stderr.txt"
install_app_exit_code=$?
adb install -r "$MEDIA_TEST_APK" > "$media_evidence/install-test.stdout.txt" 2> "$media_evidence/install-test.stderr.txt"
install_test_exit_code=$?
adb logcat -c > "$media_evidence/logcat-clear.stdout.txt" 2> "$media_evidence/logcat-clear.stderr.txt"
logcat_clear_exit_code=$?
media_classes=$(python3 -B tests/media/android-client/instrumentation_contract.py classes --output "$media_evidence" 2> "$media_evidence/source-contract.stderr.txt")
classes_exit_code=$?
set -e

for name in install-app install-test logcat-clear; do
    printf '%s\n' "=== $name stdout ==="
    cat "$media_evidence/$name.stdout.txt"
    printf '%s\n' "=== $name stderr ===" >&2
    cat "$media_evidence/$name.stderr.txt" >&2
done

instrumentation_started=false
instrumentation_exit_code=''
instrumentation_result=not_started
if (( install_app_exit_code != 0 )); then
    final_exit_code=$install_app_exit_code
elif (( install_test_exit_code != 0 )); then
    final_exit_code=$install_test_exit_code
elif (( logcat_clear_exit_code != 0 )); then
    final_exit_code=$logcat_clear_exit_code
elif (( classes_exit_code != 0 )); then
    instrumentation_result=failed
    final_exit_code=$classes_exit_code
else
    instrumentation_started=true
    set +e
    adb shell am instrument -w -r \
        -e class "$media_classes" \
        -e mediaCodec "${MEDIA_CODEC:-}" \
        "$media_test_package/androidx.test.runner.AndroidJUnitRunner" \
        > "$media_evidence/instrumentation.stdout.txt" \
        2> "$media_evidence/instrumentation.stderr.txt"
    instrumentation_exit_code=$?
    set -e

    {
        printf '%s\n' '=== instrumentation stdout ==='
        cat "$media_evidence/instrumentation.stdout.txt"
        printf '%s\n' '=== instrumentation stderr ==='
        cat "$media_evidence/instrumentation.stderr.txt"
    } > "$media_evidence/instrumentation.txt"
    printf '%s\n' '=== instrumentation stdout ==='
    cat "$media_evidence/instrumentation.stdout.txt"
    printf '%s\n' '=== instrumentation stderr ===' >&2
    cat "$media_evidence/instrumentation.stderr.txt" >&2

    if (( instrumentation_exit_code != 0 )); then
        instrumentation_result=failed
        final_exit_code=$instrumentation_exit_code
    elif ! grep -Eq 'OK \([0-9]+ tests?\)' "$media_evidence/instrumentation.txt" || \
        grep -Eq 'FAILURES!!!|INSTRUMENTATION_FAILED|Process crashed' "$media_evidence/instrumentation.txt"; then
        # AndroidJUnitRunner 有时以 0 退出但输出测试失败；继续保持失败门禁。
        instrumentation_result=failed
        final_exit_code=1
    else
        instrumentation_result=passed
        final_exit_code=0
    fi
fi

# 不因 instrumentation 失败而跳过 logcat 或设备端证据拉取。
set +e
adb logcat -d > "$media_evidence/logcat.txt" 2> "$media_evidence/logcat.stderr.txt"
logcat_exit_code=$?
adb pull \
    "/sdcard/Android/data/$media_package/files/media-evidence" \
    "$device_evidence" \
    > "$media_evidence/media-evidence-pull.stdout.txt" \
    2> "$media_evidence/media-evidence-pull.stderr.txt"
media_evidence_pull_exit_code=$?
set -e
printf '%s\n' '=== adb logcat -d stderr ===' >&2
cat "$media_evidence/logcat.stderr.txt" >&2
printf '%s\n' '=== adb pull media-evidence stdout ==='
cat "$media_evidence/media-evidence-pull.stdout.txt"
printf '%s\n' '=== adb pull media-evidence stderr ===' >&2
cat "$media_evidence/media-evidence-pull.stderr.txt" >&2

media_evidence_file_count=0
if [[ -d "$device_evidence" ]]; then
    media_evidence_file_count=$(find "$device_evidence" -type f | wc -l)
fi

if (( media_evidence_pull_exit_code != 0 )); then
    if (( media_evidence_file_count > 0 )); then
        media_evidence_state=failed_with_partial_files
    else
        media_evidence_state=pull_failed
    fi
elif (( media_evidence_file_count == 0 )); then
    media_evidence_state=pulled_empty
else
    media_evidence_state=collected
fi

collection_gate_failures=()
if (( logcat_exit_code != 0 )); then
    collection_gate_failures+=(logcat_failed)
fi
if (( media_evidence_pull_exit_code != 0 )); then
    collection_gate_failures+=(device_media_evidence_pull_failed)
elif (( media_evidence_file_count == 0 )); then
    collection_gate_failures+=(device_media_evidence_empty)
fi
if (( final_exit_code == 0 && ${#collection_gate_failures[@]} > 0 )); then
    final_exit_code=1
fi
collection_gate_failures_csv=$(IFS=,; printf '%s' "${collection_gate_failures[*]}")

export CONTROL2_EVIDENCE_ROOT="$media_evidence"
export CONTROL2_INSTRUMENTATION_STARTED="$instrumentation_started"
export CONTROL2_INSTRUMENTATION_EXIT_CODE="$instrumentation_exit_code"
export CONTROL2_INSTRUMENTATION_RESULT="$instrumentation_result"
export CONTROL2_FINAL_EXIT_CODE="$final_exit_code"
export CONTROL2_INSTALL_APP_EXIT_CODE="$install_app_exit_code"
export CONTROL2_INSTALL_TEST_EXIT_CODE="$install_test_exit_code"
export CONTROL2_LOGCAT_CLEAR_EXIT_CODE="$logcat_clear_exit_code"
export CONTROL2_LOGCAT_EXIT_CODE="$logcat_exit_code"
export CONTROL2_MEDIA_PULL_EXIT_CODE="$media_evidence_pull_exit_code"
export CONTROL2_MEDIA_EVIDENCE_FILE_COUNT="$media_evidence_file_count"
export CONTROL2_MEDIA_EVIDENCE_STATE="$media_evidence_state"
export CONTROL2_MEDIA_EVIDENCE_REMOTE_PATH="/sdcard/Android/data/$media_package/files/media-evidence"
export CONTROL2_COLLECTION_GATE_FAILURES="$collection_gate_failures_csv"

# 按同SHA源码核对每个类/方法的开始和正常结束；0退出或OK摘要不能替代真实用例。
set +e
python3 -B tests/media/android-client/instrumentation_contract.py verify --output "$media_evidence" \
    --app "$MEDIA_APP_APK" --tests "$MEDIA_TEST_APK" --exit-code "$instrumentation_exit_code"
contract_exit_code=$?
set -e
if (( contract_exit_code != 0 )); then
    final_exit_code=1
    instrumentation_result=failed
    collection_gate_failures+=(source_bound_instrumentation_failed)
fi
collection_gate_failures_csv=$(IFS=,; printf '%s' "${collection_gate_failures[*]}")
export CONTROL2_INSTRUMENTATION_RESULT="$instrumentation_result"
export CONTROL2_FINAL_EXIT_CODE="$final_exit_code"
export CONTROL2_COLLECTION_GATE_FAILURES="$collection_gate_failures_csv"

# 写入状态、逐文件 SHA-256 manifest 和便于标准工具校验的 SHA256SUMS。
set +e
python3 -B - "$media_evidence" <<'PY'
import hashlib
import json
import os
import sys
from pathlib import Path

root = Path(sys.argv[1])

def optional_int(name):
    value = os.environ.get(name, "")
    return int(value) if value else None

def files_under_root():
    return sorted(
        (path for path in root.rglob("*") if path.is_file() and not path.is_symlink()),
        key=lambda path: path.relative_to(root).as_posix(),
    )

started = os.environ["CONTROL2_INSTRUMENTATION_STARTED"] == "true"
instrumentation_exit = optional_int("CONTROL2_INSTRUMENTATION_EXIT_CODE")
status = {
    "schema_version": 1,
    "instrumentation": {
        "started": started,
        "adb_exit_code": instrumentation_exit,
        "result": os.environ["CONTROL2_INSTRUMENTATION_RESULT"],
        "output": {
            "combined": "instrumentation.txt",
            "stdout": "instrumentation.stdout.txt",
            "stderr": "instrumentation.stderr.txt",
        },
    },
    "setup": {
        "install_app_exit_code": int(os.environ["CONTROL2_INSTALL_APP_EXIT_CODE"]),
        "install_test_exit_code": int(os.environ["CONTROL2_INSTALL_TEST_EXIT_CODE"]),
        "logcat_clear_exit_code": int(os.environ["CONTROL2_LOGCAT_CLEAR_EXIT_CODE"]),
    },
    "collection": {
        "logcat": {
            "exit_code": int(os.environ["CONTROL2_LOGCAT_EXIT_CODE"]),
            "state": "collected" if int(os.environ["CONTROL2_LOGCAT_EXIT_CODE"]) == 0 else "collection_failed",
            "stdout": "logcat.txt",
            "stderr": "logcat.stderr.txt",
        },
        "device_media_evidence": {
            "remote_path": os.environ["CONTROL2_MEDIA_EVIDENCE_REMOTE_PATH"],
            "local_path": "device-media-evidence/",
            "pull_exit_code": int(os.environ["CONTROL2_MEDIA_PULL_EXIT_CODE"]),
            "state": os.environ["CONTROL2_MEDIA_EVIDENCE_STATE"],
            "file_count": int(os.environ["CONTROL2_MEDIA_EVIDENCE_FILE_COUNT"]),
            "pull_stdout": "media-evidence-pull.stdout.txt",
            "pull_stderr": "media-evidence-pull.stderr.txt",
        },
        "gate_failures": [item for item in os.environ.get("CONTROL2_COLLECTION_GATE_FAILURES", "").split(",") if item],
        "manifest": {
            "state": "generated",
            "exit_code": 0,
            "file": "collection-manifest.json",
        },
    },
    "final_exit_code": int(os.environ["CONTROL2_FINAL_EXIT_CODE"]),
    "sha256_file": "SHA256SUMS",
}
(root / "collection-status.json").write_text(
    json.dumps(status, ensure_ascii=False, indent=2) + "\n", encoding="utf-8"
)

entries = []
for path in files_under_root():
    relative = path.relative_to(root).as_posix()
    if relative in {"collection-manifest.json", "SHA256SUMS"}:
        continue
    digest = hashlib.sha256(path.read_bytes()).hexdigest()
    entries.append({"path": relative, "size_bytes": path.stat().st_size, "sha256": digest})
manifest = {
    "schema_version": 1,
    "algorithm": "sha256",
    "root": ".",
    "files": entries,
}
(root / "collection-manifest.json").write_text(
    json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8"
)

sums = []
for path in files_under_root():
    relative = path.relative_to(root).as_posix()
    if relative == "SHA256SUMS":
        continue
    digest = hashlib.sha256(path.read_bytes()).hexdigest()
    sums.append(f"{digest}  {relative}")
(root / "SHA256SUMS").write_text("\n".join(sums) + "\n", encoding="utf-8")
PY
manifest_exit_code=$?
set -e
if (( manifest_exit_code != 0 )); then
    if (( final_exit_code == 0 )); then
        final_exit_code=1
    fi
    printf '证据清单生成失败，python3 退出码=%s；最终退出码=%s。\n' \
        "$manifest_exit_code" "$final_exit_code" \
        > "$media_evidence/collection-manifest-error.txt"
    rm -f "$media_evidence/collection-manifest.json" "$media_evidence/SHA256SUMS"

    instrumentation_exit_code_json=null
    if [[ -n "$instrumentation_exit_code" ]]; then
        instrumentation_exit_code_json=$instrumentation_exit_code
    fi
    fallback_gate_failures_json='['
    for failure in "${collection_gate_failures[@]}"; do
        fallback_gate_failures_json+="\"$failure\","
    done
    fallback_gate_failures_json+='"manifest_generation_failed"]'
    set +e
    printf '{\n  "schema_version": 1,\n  "instrumentation": {"started": %s, "adb_exit_code": %s, "result": "%s"},\n  "setup": {"install_app_exit_code": %s, "install_test_exit_code": %s, "logcat_clear_exit_code": %s},\n  "collection": {"logcat": {"exit_code": %s, "state": "%s", "stderr": "logcat.stderr.txt"}, "device_media_evidence": {"pull_exit_code": %s, "state": "%s", "file_count": %s, "pull_stderr": "media-evidence-pull.stderr.txt"}, "gate_failures": %s, "manifest": {"state": "generation_failed", "exit_code": %s}},\n  "final_exit_code": %s,\n  "manifest_error": "collection-manifest-error.txt",\n  "sha256_file": null\n}\n' \
        "$instrumentation_started" \
        "$instrumentation_exit_code_json" \
        "$instrumentation_result" \
        "$install_app_exit_code" \
        "$install_test_exit_code" \
        "$logcat_clear_exit_code" \
        "$logcat_exit_code" \
        "$([[ "$logcat_exit_code" == 0 ]] && printf collected || printf collection_failed)" \
        "$media_evidence_pull_exit_code" \
        "$media_evidence_state" \
        "$media_evidence_file_count" \
        "$fallback_gate_failures_json" \
        "$manifest_exit_code" \
        "$final_exit_code" \
        > "$media_evidence/collection-status.json"
    status_fallback_exit_code=$?
    set -e
    if (( status_fallback_exit_code != 0 )); then
        printf '无法写入证据状态回退文件，shell 退出码=%s。\n' "$status_fallback_exit_code" >&2
    fi
fi

if (( final_exit_code != 0 )); then
    if [[ "$instrumentation_result" == failed ]]; then
        echo 'Android instrumentation 未通过；已保留 runner 输出和可取得的设备诊断。' >&2
    else
        echo '必需的 logcat、设备媒体证据或证据清单未完整生成；hosted 媒体验收失败。' >&2
    fi
fi
exit "$final_exit_code"
