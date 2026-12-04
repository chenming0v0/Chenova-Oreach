#!/usr/bin/env bash
# SPDX-License-Identifier: AGPL-3.0-only
# 仅交由真正 GitHub 云端 Linux runner 执行；本机不执行此脚本。
set -euo pipefail
[[ "${GITHUB_ACTIONS:-}" == true && "${RUNNER_ENVIRONMENT:-}" == github-hosted && "${RUNNER_OS:-}" == Linux ]] || { echo 'Requires GitHub hosted Linux runner' >&2; exit 2; }
media_machine="${COMPUTERNAME:-${HOSTNAME:-}}"
[[ "${media_machine,,}" != hei1491 ]] || exit 2
: "${ANDROID_NDK_HOME:?NDK 28.2.13676358}"
: "${HOST_DEPS:?每个ABI已构建的静态PIC依赖前缀父目录}"
: "${MEDIA_SOURCES:?07校验并展开的固定源码目录}"
: "${HOST_SUNSHINE_SOURCE:?来源账本中的prepared/sunshine-android-base}"
: "${HOST_OUTPUT:?独立云端构建与产物目录}"
root_dir="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/../../.." && pwd)"
mkdir -p "$HOST_OUTPUT"
for abi in x86_64 arm64-v8a; do
    prefix="$HOST_DEPS/$abi"
    cmake -S "$root_dir/engine/host/android" -B "$HOST_OUTPUT/$abi" -G Ninja \
        -DCMAKE_TOOLCHAIN_FILE="$ANDROID_NDK_HOME/build/cmake/android.toolchain.cmake" \
        -DANDROID_ABI="$abi" -DANDROID_PLATFORM=android-24 -DANDROID_STL=c++_shared \
        -DCMAKE_BUILD_TYPE=RelWithDebInfo -DCMAKE_PREFIX_PATH="$prefix" \
        -DOPENSSL_ROOT_DIR="$prefix" -DCURL_USE_STATIC_LIBS=TRUE \
        -DOREACH_SUNSHINE_SOURCE_DIR="$HOST_SUNSHINE_SOURCE" \
        -DOREACH_SUNSHINE_COMMON_C_DIR="$MEDIA_SOURCES/sunshine-common-c" \
        -DOREACH_NANORS_DIR="$MEDIA_SOURCES/nanors-a9b1636f9c" \
        -DOREACH_SIMPLE_WEB_SERVER_DIR="$MEDIA_SOURCES/simple-web-server" \
        -DOREACH_SUNSHINE_ENET_INCLUDE_DIR="$prefix/include" \
        -DOREACH_SUNSHINE_ENET_LIBRARY="$prefix/lib/libenet.a" \
        -DOREACH_FFMPEG_INCLUDE_DIR="$prefix/include" \
        -DOPUS_INCLUDE_DIR="$prefix/include" -DOPUS_LIBRARY="$prefix/lib/libopus.a" \
        2>&1 | tee "$HOST_OUTPUT/configure-$abi.log"
    cmake --build "$HOST_OUTPUT/$abi" --target oreach_android_host --parallel 2 \
        2>&1 | tee "$HOST_OUTPUT/build-$abi.log"
    llvm_bin="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin"
    "$llvm_bin/llvm-nm" -D --defined-only "$HOST_OUTPUT/$abi/liboreach_android_host.so" > "$HOST_OUTPUT/symbols-$abi.txt"
    "$llvm_bin/llvm-readelf" -dW -lW "$HOST_OUTPUT/$abi/liboreach_android_host.so" > "$HOST_OUTPUT/elf-$abi.txt"
    python3 "$root_dir/tests/media/android-host/check_exports.py" "$HOST_OUTPUT/symbols-$abi.txt" "$HOST_OUTPUT/elf-$abi.txt"
    if [[ "$abi" == x86_64 ]]; then target=x86_64-linux-android24; else target=aarch64-linux-android24; fi
    "$llvm_bin/$target-clang" -std=gnu11 -I"$root_dir/engine/native/include" \
        "$root_dir/tests/media/android-host/abi_smoke.c" -ldl -o "$HOST_OUTPUT/$abi/abi-smoke"
done
java_src="$root_dir/engine/host/android/java/io/github/chenming0v0/oreach/media/host"
mkdir -p "$HOST_OUTPUT/avc-test"
javac -d "$HOST_OUTPUT/avc-test" "$java_src/AvcAccessUnits.java" "$root_dir/tests/media/android-host/AvcAccessUnitsTest.java"
java -cp "$HOST_OUTPUT/avc-test" io.github.chenming0v0.oreach.media.host.AvcAccessUnitsTest
