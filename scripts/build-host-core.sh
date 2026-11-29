#!/usr/bin/env bash
# SPDX-License-Identifier: AGPL-3.0-or-later
#
# 在 MSYS2 UCRT64 环境中从 Sunshine 源码构建 MoFo 宿主核心（GPLv3 二改）。
# 上游固定 tag，应用 engine/host-core/patches 下的补丁，产出 out/host-core。
set -euo pipefail

SUNSHINE_TAG="${SUNSHINE_TAG:-v2026.914.233613}"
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

echo "==> 应用 MoFo 补丁"
for patch in "${ROOT}"/engine/host-core/patches/*.patch; do
  echo "    - $(basename "${patch}")"
  git -C "${SRC}" apply --verbose "${patch}"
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
if command -v ntldd >/dev/null 2>&1; then
  ntldd -R "${OUT}/mofo-host-core.exe" \
    | sed -n 's/.*=> \\(.*\\.dll\\).*/\\1/p' \
    | while IFS= read -r dll; do
        unix="$(cygpath -u "${dll}" 2>/dev/null || true)"
        [[ -n "${unix}" && -f "${unix}" ]] && cp -n "${unix}" "${OUT}/" || true
      done
else
  echo "警告: ntldd 不可用，回退 ldd 直接依赖"
  ldd "${OUT}/mofo-host-core.exe" | awk '/\\/ucrt64\\/bin\\// {print $3}' | while IFS= read -r dll; do
    cp -n "${dll}" "${OUT}/" || true
  done
fi

echo "==> 产物清单"
find "${OUT}" -maxdepth 2 -type f | sort | head -40
du -sh "${OUT}"
