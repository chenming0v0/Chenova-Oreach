#!/usr/bin/env bash
# SPDX-License-Identifier: AGPL-3.0-only
# 只在真正云端 AVD/设备上，把同轮 Windows 被控端真实 offer 送入正式 Android 启动配置。
set -euo pipefail
if [[ "${GITHUB_ACTIONS:-}" != true || "${COMPUTERNAME:-}" == HEI1491 || "${HOSTNAME:-}" == hei1491 ]]; then
    echo '仅在真正云端已启动的 AVD/设备 runner 执行。' >&2
    exit 2
fi
: "${ANDROID_SERIAL:?指定云端 emulator 或设备序列号}"
: "${MEDIA_APP_APK:?指定已集成的 debug 应用 APK}"
: "${MEDIA_TEST_APK:?指定已集成的 androidTest APK}"
: "${WINDOWS_OFFER_JSON:?指定同轮 Windows 被控端合同 JSON}"

package=io.github.chenming0v0.oreach.control2.debug
test_package=${package}.test
class=io.github.chenming0v0.oreach.android.media.client.WindowsHostOfferConformanceTest
evidence=${MEDIA_EVIDENCE:-build/media-evidence/android-windows-offer}
mkdir -p "$evidence"

offer_base64=$(base64 -w0 "$WINDOWS_OFFER_JSON")

set +e
adb install -r "$MEDIA_APP_APK" > "$evidence/install-app.txt" 2>&1
install_app=$?
adb install -r "$MEDIA_TEST_APK" > "$evidence/install-test.txt" 2>&1
install_test=$?
adb logcat -c > "$evidence/logcat-clear.txt" 2>&1
adb shell am instrument -w -r \
    -e class "$class" \
    -e offerBase64 "$offer_base64" \
    "$test_package/androidx.test.runner.AndroidJUnitRunner" > "$evidence/instrumentation.txt" 2>&1
instrumentation=$?
adb logcat -d > "$evidence/logcat.txt" 2>&1
logcat=$?
set -e

cat "$evidence/instrumentation.txt"
if (( install_app != 0 || install_test != 0 )); then
    echo 'APK 安装失败，合同测试未启动。' >&2
    exit 1
fi
if (( instrumentation != 0 )) || ! grep -Eq 'OK \(1 test\)' "$evidence/instrumentation.txt" || \
    grep -Eq 'FAILURES!!!|INSTRUMENTATION_FAILED|Process crashed' "$evidence/instrumentation.txt"; then
    echo 'Windows 被控端 offer 未通过 Android 正式启动配置/输入合同。' >&2
    exit 1
fi
if (( logcat != 0 )); then
    echo '设备 logcat 未完整收集。' >&2
    exit 1
fi
printf 'Windows host offer conformance passed: %s\n' "$class"
