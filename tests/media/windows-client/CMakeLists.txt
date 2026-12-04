# SPDX-License-Identifier: GPL-3.0-only
cmake_minimum_required(VERSION 3.24)
if(CMAKE_SOURCE_DIR STREQUAL CMAKE_CURRENT_SOURCE_DIR)
    project(oreach_windows_media_validation LANGUAGES C CXX)
    set(OREACH_WINDOWS_MEDIA_TESTS OFF CACHE BOOL "" FORCE)
    add_subdirectory(../../../engine/client/windows media)
    enable_testing()
endif()
set(MEDIA_NATIVE ${CMAKE_CURRENT_SOURCE_DIR}/../../../engine/client/windows/native)
# 既有 cloud_checks.py 仅运行并打包 renderer_smoke；入口串行保留旧两轮并追加重排回归。
set_source_files_properties(renderer_smoke.cpp PROPERTIES COMPILE_DEFINITIONS "wmain=renderer_smoke_original_main")
add_executable(renderer_smoke renderer_smoke.cpp test_window.cpp stream_observation.cpp
    reorder/cloud_main.cpp reorder/fixture.cpp reorder/sink_regression.cpp reorder/bridge_regression.cpp
    ${MEDIA_NATIVE}/moonlight_bridge.cpp
    ${MEDIA_NATIVE}/../vendor/moonlight-qt/h264bitstream/h264_nal.c)
# EXE 内直接复用未修改的 bridge 做引用生命周期测试；真实 sink 场景仍调用生产 DLL 的 C ABI。
target_include_directories(renderer_smoke PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}
    ${MEDIA_NATIVE}/../compat ${MEDIA_NATIVE}/../vendor/moonlight-qt/h264bitstream)
add_executable(input_roundtrip input_roundtrip.cpp)
add_executable(abi_loader abi_loader.c)
foreach(target renderer_smoke input_roundtrip abi_loader)
    target_include_directories(${target} PRIVATE ../../../engine/native/include ${MEDIA_NATIVE})
    target_compile_definitions(${target} PRIVATE WIN32_LEAN_AND_MEAN NOMINMAX SDL_MAIN_HANDLED)
    if(MSVC)
        target_compile_options(${target} PRIVATE /utf-8)
    endif()
endforeach()
target_compile_features(renderer_smoke PRIVATE cxx_std_17)
target_compile_features(input_roundtrip PRIVATE cxx_std_17)
target_link_libraries(renderer_smoke PRIVATE oreach_windows_media PkgConfig::FFMPEG PkgConfig::OPUS PkgConfig::SDL user32)
target_link_libraries(input_roundtrip PRIVATE user32 gdi32)
target_link_libraries(abi_loader PRIVATE user32)
# 测试执行由 run_cloud.py 显式调度；不在配置阶段或普通 cargo build 中运行。
install(TARGETS renderer_smoke input_roundtrip abi_loader RUNTIME DESTINATION tests/windows-client)

# 独立配置/清理验证由父集成显式运行，不改动 renderer/reorder 的入口。
add_subdirectory(mode_probe)

if(MINGW)
    target_link_options(renderer_smoke PRIVATE -municode)
    target_link_options(input_roundtrip PRIVATE -municode)
    target_link_options(abi_loader PRIVATE -municode)
endif()
