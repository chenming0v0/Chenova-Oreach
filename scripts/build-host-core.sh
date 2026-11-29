#!/usr/bin/env bash
# SPDX-License-Identifier: AGPL-3.0-or-later
#
# 在 MSYS2 UCRT64 环境中从 Sunshine 源码构建 MoFo 宿主核心（GPLv3 二改）。
# 上游固定 tag，应用 engine/host-core/patches 下的补丁，产出 out/host-core。
set -euo pipefail

# 该 tag 的 package-lock.cmake 固定了可用的 build-deps（v2026.1017.131201）；
# 旧 tag v2026.914 指向不存在的 build-deps 标签，会导致 nv_codec_headers/FFmpeg 下载失败。
SUNSHINE_TAG="${SUNSHINE_TAG:-v2026.1128.53041}"
SUNSHINE_REPO="${SUNSHINE_REPO:-https://github.com/LizardByte/Sunshine.git}"

ROOT="$(pwd)"
if [[ -n "${GITHUB_WORKSPACE:-}" ]]; then
  ROOT="$(cygpath -u "${GITHUB_WORKSPACE}")"
fi
cd "${ROOT}"

SRC="${ROOT}/.cache/sunshine-src"
OUT="${ROOT}/out/host-core"
rm -rf "${SRC}" "${OUT}"
mkdir -p "${OUT}/assets"

echo "==> 克隆 Sunshine ${SUNSHINE_TAG}"
git clone --depth 1 --branch "${SUNSHINE_TAG}" "${SUNSHINE_REPO}" "${SRC}"

echo "==> 初始化构建所需子模块"
git -C "${SRC}" submodule update --init --recursive \
  third-party/build-deps \
  third-party/moonlight-common-c \
  third-party/Simple-Web-Server \
  third-party/lizardbyte-common \
  third-party/libdisplaydevice \
  third-party/libvirtualhid \
  third-party/ViGEmClient \
  third-party/nvapi

echo "==> 应用 MoFo 补丁"
NORM_PATCHES="${ROOT}/.cache/patches"
mkdir -p "${NORM_PATCHES}"
for patch in "${ROOT}"/engine/host-core/patches/*.patch; do
  name="$(basename "${patch}")"
  sed 's/\r$//' "${patch}" > "${NORM_PATCHES}/${name}"
  echo "    - ${name}"
  git -C "${SRC}" apply --verbose "${NORM_PATCHES}/${name}"
done

echo "==> 配置（无托盘 / 无 Web 前端 / 绑定本机）"
cmake -B "${SRC}/build" -G Ninja -S "${SRC}" \
  -DCMAKE_BUILD_TYPE=Release \
  -DCMAKE_POLICY_VERSION_MINIMUM=3.5 \
  -DSUNSHINE_ENABLE_TRAY=OFF \
  -DSUNSHINE_USE_STATIC_QT=OFF \
  -DSUNSHINE_BUILD_WEB_UI=OFF \
  -DBUILD_TESTS=OFF \
  -DBUILD_DOCS=OFF \
  -DBUILD_WERROR=OFF \
  -DCUDA_FAIL_ON_MISSING=OFF \
  -DSUNSHINE_PUBLISHER_NAME=MoFo \
  -DSUNSHINE_PUBLISHER_WEBSITE="https://github.com/chenming0v0/MoFo-Remote" \
  -DSUNSHINE_PUBLISHER_ISSUE_URL="https://github.com/chenming0v0/MoFo-Remote/issues"

echo "==> 编译"
ninja -C "${SRC}/build" sunshine

echo "==> 收集产物"
cp "${SRC}/build/sunshine.exe" "${OUT}/mofo-host-core.exe"
cp -a "${SRC}/src_assets/common/assets/." "${OUT}/assets/"
cp -a "${SRC}/src_assets/windows/assets/." "${OUT}/assets/"
cp "${SRC}/LICENSE" "${OUT}/LICENSE-Sunshine.txt"
if [[ -f "${SRC}/NOTICE" ]]; then
  cp "${SRC}/NOTICE" "${OUT}/NOTICE-Sunshine.txt"
fi
cp "${ROOT}/engine/host-core/HOST-CORE-SOURCE.md" "${OUT}/HOST-CORE-SOURCE.md"

{
  echo "upstream=${SUNSHINE_REPO}"
  echo "tag=${SUNSHINE_TAG}"
  echo "commit=$(git -C "${SRC}" rev-parse HEAD)"
  echo "patches=$(ls "${ROOT}/engine/host-core/patches" | tr '\n' ' ')"
  echo "config=-DSUNSHINE_ENABLE_TRAY=OFF -DSUNSHINE_BUILD_WEB_UI=OFF -DSUNSHINE_PUBLISHER_NAME=MoFo"
} > "${OUT}/HOST-CORE-BUILD.txt"

echo "==> 收集 MinGW 运行库"
declare -A seen=()
queue=("${OUT}/mofo-host-core.exe")
while ((${#queue[@]})); do
  file="${queue[0]}"
  queue=("${queue[@]:1}")
  while IFS= read -r dll; do
    [[ -n "${dll}" && -f "${dll}" ]] || continue
    base="$(basename "${dll}")"
    [[ -n "${seen[${base}]:-}" ]] && continue
    seen["${base}"]=1
    cp -n "${dll}" "${OUT}/" || true
    queue+=("${dll}")
  done < <(ldd "${file}" 2>/dev/null | awk '/\\/ucrt64\\/bin\\// {print $3}')
done

echo "==> 产物清单"
find "${OUT}" -maxdepth 2 -type f | sort | head -40
du -sh "${OUT}"
