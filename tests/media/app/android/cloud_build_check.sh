#!/usr/bin/env bash
# SPDX-License-Identifier: AGPL-3.0-only
set -euo pipefail
[[ "${GITHUB_ACTIONS:-}" == true && "${RUNNER_ENVIRONMENT:-}" == github-hosted ]] || {
  printf '%s\n' '只允许真正 GitHub hosted 云端构建/运行' >&2; exit 2;
}
: "${ABI:?需要 x86_64 或 arm64-v8a}"
: "${NATIVE_STAGING:?需要任务68实际产物目录，内含 ABI 子目录}"
: "${BINDGEN:?需要与主库同 revision 的 oreach-bindgen 可执行文件绝对路径}"
: "${MEDIA_TEST_JNI:?需要任务55构建的实际 instrumentation JNI，内含 ABI 子目录}"
mkdir -p "androidApp/build/generated/jniLibs/$ABI" androidApp/build/generated/uniffi/kotlin \
  "androidApp/build/generated/androidMediaTestJni/$ABI" androidApp/build/generated/androidMediaTestAssets/media \
  build/media-evidence/app-android-build
for lib in oreach_engine oreach_android_host oreach_android_media oreach_media_client oreach_tsnet; do
  test -f "$NATIVE_STAGING/$ABI/lib$lib.so"
  cp "$NATIVE_STAGING/$ABI/lib$lib.so" "androidApp/build/generated/jniLibs/$ABI/"
done
cp "$NATIVE_STAGING/$ABI/libc++_shared.so" "androidApp/build/generated/jniLibs/$ABI/"
cp "$MEDIA_TEST_JNI/$ABI/liboreach_android_media_test.so" "androidApp/build/generated/androidMediaTestJni/$ABI/"
"$BINDGEN" generate "androidApp/build/generated/jniLibs/$ABI/liboreach_engine.so" --language kotlin \
  --config engine/ffi/uniffi-android.toml --out-dir androidApp/build/generated/uniffi/kotlin --no-format
python3 tests/media/android-client/make_fixtures.py --output androidApp/build/generated/androidMediaTestAssets/android-media
ffmpeg -y -f lavfi -i sine=frequency=440:sample_rate=48000 -t 4 -ac 2 \
  androidApp/build/generated/androidMediaTestAssets/media/tone.wav
bash gradlew --no-daemon --stacktrace :androidApp:assembleDebug :androidApp:assembleDebugAndroidTest \
  -PandroidAbis="$ABI" -PmediaInstrumentation=true 2>&1 | tee build/media-evidence/app-android-build/gradle.txt
# release R8 使用既有签名环境在独立 arm64 job 运行 :androidApp:assembleRelease。
