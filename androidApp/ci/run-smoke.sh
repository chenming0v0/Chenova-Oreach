#!/usr/bin/env bash
# SPDX-License-Identifier: AGPL-3.0-only
set -euo pipefail
mkdir -p dist
PAGE_SIZE="$(adb shell getconf PAGE_SIZE | tr -d '\r')"
[[ "$PAGE_SIZE" == "$1" ]]
printf '%s\n' "$PAGE_SIZE" > dist/page-size.txt
adb install -r inputs/Chenova-Oreach-v0.1.0-control2.1-android-x86_64-debug.apk
adb install -r inputs/androidApp-debug-androidTest.apk
APP=io.github.chenming0v0.oreach.control2.debug
TEST=io.github.chenming0v0.oreach.android.AndroidSmokeTest
SDK="$(adb shell getprop ro.build.version.sdk | tr -d '\r')"
if (( SDK >= 37 )); then
  adb shell pm revoke "$APP" android.permission.ACCESS_LOCAL_NETWORK
fi
if (( SDK >= 33 )); then
  adb shell pm revoke "$APP" android.permission.POST_NOTIFICATIONS
fi
adb shell am start -W -n "$APP/io.github.chenming0v0.oreach.android.MainActivity"
# 权限拒绝必须先运行，后续真实 UDP 用例才授予局域网权限。
run_test() {
  local method="$1"
  local test_class="${2:-$TEST}"
  adb shell am instrument -w -r -e class "$test_class#$method" \
    "$APP.test/androidx.test.runner.AndroidJUnitRunner" | tee "dist/$method.txt"
  python3 - "dist/$method.txt" <<'PY'
import re, sys
from pathlib import Path
text = Path(sys.argv[1]).read_text()
if not re.search(r'OK \(1 test\)', text) or re.search(r'FAILURES!!!|INSTRUMENTATION_FAILED|Process crashed|shortMsg=', text):
    raise SystemExit('Instrumentation failed; see the individual test report.')
PY
}
run_test deniedLanStopsBeforeService
run_test nativeIdentitySurvivesEngineRestart
run_test encryptedStoreIsolatedAndAuthenticated
run_test directEncryptedRoundTrip
run_test foregroundSurvivesRotationAndStopsFromNotification
run_test rotationDuringHandshakeKeepsApplicationSession io.github.chenming0v0.oreach.android.SessionLifecycleTest
run_test explicitStopDuringHandshakeRejectsLateSuccess io.github.chenming0v0.oreach.android.SessionLifecycleTest
run_test rotationDuringLogoutClearsOnlySelectedKeystoreToken io.github.chenming0v0.oreach.android.AccountLifecycleTest
printf '%s\n' 'All Android smoke checks passed.' > dist/smoke-passed.txt
