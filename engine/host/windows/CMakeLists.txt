# SPDX-License-Identifier: AGPL-3.0-only
cmake_minimum_required(VERSION 3.25)
project(oreach_windows_host LANGUAGES NONE)
find_package(Python3 REQUIRED COMPONENTS Interpreter)
include(ExternalProject)
set(OREACH_SUNSHINE_SOURCE "" CACHE PATH "已按媒体锁获取且包含子模块的固定 Sunshine 源码")
set(OREACH_HOST_STAGE "${CMAKE_BINARY_DIR}/stage/resources/media/sunshine" CACHE PATH "随包 host 输出目录")
set(OREACH_SUNSHINE_EXTRA_CMAKE_ARGS "" CACHE STRING "构建 owner 提供锁定依赖及工具链参数")
if(NOT WIN32 OR NOT EXISTS "${OREACH_SUNSHINE_SOURCE}/CMakeLists.txt")
  message(FATAL_ERROR "需在云端 Windows UCRT64 提供 OREACH_SUNSHINE_SOURCE")
endif()
ExternalProject_Add(oreach_sunshine
  SOURCE_DIR "${OREACH_SUNSHINE_SOURCE}"
  BINARY_DIR "${CMAKE_BINARY_DIR}/sunshine"
  DOWNLOAD_COMMAND ""
  UPDATE_COMMAND ""
  PATCH_COMMAND "${Python3_EXECUTABLE}" "${CMAKE_CURRENT_LIST_DIR}/upstream/apply_patch.py" --source <SOURCE_DIR>
    COMMAND patch --batch --forward --fuzz=0 -p1 -d <SOURCE_DIR> -i "${CMAKE_CURRENT_LIST_DIR}/upstream/0002-session-display-switch.patch"
  CMAKE_ARGS -DCMAKE_BUILD_TYPE=Release -DBUILD_TESTS=OFF -DBUILD_DOCS=OFF
    -DSUNSHINE_ASSETS_DIR=assets -DSUNSHINE_ENABLE_TRAY=OFF
    -DLIBVIRTUALHID_BUILD_WINDOWS_DRIVER=OFF -DLIBVIRTUALHID_BUILD_WINDOWS_BROKER=OFF
    -DLIBVIRTUALHID_BUILD_TOOLS=OFF ${OREACH_SUNSHINE_EXTRA_CMAKE_ARGS}
  BUILD_COMMAND "${CMAKE_COMMAND}" --build <BINARY_DIR> --target sunshine web-ui
  INSTALL_COMMAND "${Python3_EXECUTABLE}" "${CMAKE_CURRENT_LIST_DIR}/upstream/stage.py"
    --source <SOURCE_DIR> --build <BINARY_DIR> --output "${OREACH_HOST_STAGE}"
)
