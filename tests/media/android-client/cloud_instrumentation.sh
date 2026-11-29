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
mkdir -p "$media_evidence"
adb install -r "$MEDIA_APP_APK"
adb install -r "$MEDIA_TEST_APK"
adb logcat -c
adb shell am instrument -w -r \
    -e class io.github.chenming0v0.oreach.android.media.client.AndroidMediaSinkTest,io.github.chenming0v0.oreach.android.media.client.ClientInputMapperTest \
    -e mediaCodec "${MEDIA_CODEC:-}" \
    "$media_test_package/androidx.test.runner.AndroidJUnitRunner" | tee "$media_evidence/instrumentation.txt"
adb logcat -d > "$media_evidence/logcat.txt"
adb pull "/sdcard/Android/data/$media_package/files/media-evidence" "$media_evidence"
if ! grep -Eq 'OK \([0-9]+ tests?\)' "$media_evidence/instrumentation.txt" || grep -Eq 'FAILURES!!!|INSTRUMENTATION_FAILED|Process crashed' "$media_evidence/instrumentation.txt"; then
    echo '真实 instrumentation 未通过；保留日志与 PixelCopy 证据。' >&2
    exit 1
fi
