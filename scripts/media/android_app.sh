#!/usr/bin/env bash
# SPDX-License-Identifier: AGPL-3.0-only
set -euo pipefail
[[ "${GITHUB_ACTIONS:-}" == true && "${RUNNER_ENVIRONMENT:-}" == github-hosted && "${RUNNER_OS:-}" == Linux ]] || exit 2
media_machine="${COMPUTERNAME:-${HOSTNAME:-}}"
[[ "${media_machine,,}" != hei1491 ]] || exit 2
root_dir="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$root_dir"
mkdir -p build/media-app-logs
export OREACH_ANDROID_HOST_LIB_DIR="$root_dir/androidApp/build/generated/jniLibs/x86_64"
(
    cd engine/native/tsnet
    export CC="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin/x86_64-linux-android28-clang"
    export CGO_ENABLED=1 GOOS=android GOARCH=amd64 GOFLAGS="-mod=readonly -tags=ts_omit_logtail" GOTOOLCHAIN=local
    export TS_NO_LOGS_NO_SUPPORT=true
    go build -trimpath -buildvcs=false -buildmode=c-shared \
        -ldflags='-extldflags=-Wl,-z,max-page-size=16384,-z,common-page-size=16384,-soname,liboreach_tsnet.so' \
        -o "$OREACH_ANDROID_HOST_LIB_DIR/liboreach_tsnet.so" .
    go mod verify
    python3 -B ci/package.py "$root_dir/build/media-app-tunnel"
) 2>&1 | tee build/media-app-logs/tsnet.log
(
    cd engine
    cargo +1.100.1 ndk -t x86_64 --platform 24 -o "$root_dir/androidApp/build/generated/jniLibs" \
        build --release --locked -p oreach-ffi --lib
    cargo +1.100.1 run --locked -p oreach-bindgen -- generate \
        "$root_dir/androidApp/build/generated/jniLibs/x86_64/liboreach_engine.so" \
        --language kotlin --config ffi/uniffi-android.toml \
        --out-dir "$root_dir/androidApp/build/generated/uniffi/kotlin" --no-format
) 2>&1 | tee build/media-app-logs/engine.log
bash gradlew --no-daemon -PandroidAbis=x86_64 :androidApp:assembleDebug :androidApp:assembleDebugAndroidTest \
    2>&1 | tee build/media-app-logs/gradle.log
python3 -B scripts/media/check_android_apks.py \
    --app androidApp/build/outputs/apk/debug/androidApp-debug.apk \
    --tests androidApp/build/outputs/apk/androidTest/debug/androidApp-debug-androidTest.apk \
    --ndk "$ANDROID_NDK_HOME" --output build/media-app-logs/apk-audit
"$ANDROID_HOME/cmdline-tools/latest/bin/apkanalyzer" manifest print androidApp/build/outputs/apk/debug/androidApp-debug.apk \
    > build/media-app-logs/AndroidManifest.xml
python3 -B scripts/media/check_moonlight_apk.py --debug \
    --manifest build/media-app-logs/AndroidManifest.xml --output build/media-app-logs/moonlight-apk.json
for apk in androidApp/build/outputs/apk/debug/androidApp-debug.apk androidApp/build/outputs/apk/androidTest/debug/androidApp-debug-androidTest.apk; do
    "$ANDROID_HOME/build-tools/37.0.0/zipalign" -c -P 16 -v 4 "$apk"
done > build/media-app-logs/zipalign.log
