# SPDX-License-Identifier: GPL-3.0-only
cmake_minimum_required(VERSION 3.24)
project(oreach_windows_media LANGUAGES C CXX)
if(NOT WIN32 OR NOT CMAKE_SIZEOF_VOID_P EQUAL 8)
    message(FATAL_ERROR "Windows media sinks require Windows x64")
endif()
find_package(PkgConfig REQUIRED)
pkg_check_modules(FFMPEG REQUIRED IMPORTED_TARGET GLOBAL libavcodec>=60 libavutil>=58 libswscale>=7)
pkg_check_modules(SDL REQUIRED IMPORTED_TARGET GLOBAL sdl2>=2.32.10)
pkg_check_modules(OPUS REQUIRED IMPORTED_TARGET GLOBAL opus>=1.6.1)
set(MOONLIGHT ${CMAKE_CURRENT_SOURCE_DIR}/vendor/moonlight-qt)
set(ML_RENDERERS ${MOONLIGHT}/app/streaming/video/ffmpeg-renderers)
set(ML_SHADERS ${MOONLIGHT}/app/shaders)
set(SHADER_OUTPUT ${CMAKE_CURRENT_BINARY_DIR}/moonlight_shaders.cpp)
add_custom_command(OUTPUT ${SHADER_OUTPUT}
    COMMAND ${CMAKE_COMMAND} -DSHADERS=${ML_SHADERS} -DOUTPUT=${SHADER_OUTPUT}
        -P ${CMAKE_CURRENT_SOURCE_DIR}/cmake/embed_shaders.cmake
    DEPENDS cmake/embed_shaders.cmake
        ${ML_SHADERS}/d3d11_vertex.fxc ${ML_SHADERS}/d3d11_overlay_pixel.fxc
        ${ML_SHADERS}/d3d11_yuv420_pixel.fxc ${ML_SHADERS}/d3d11_ayuv_pixel.fxc
        ${ML_SHADERS}/d3d11_y410_pixel.fxc
    VERBATIM)
add_subdirectory(native/gap)
add_library(oreach_windows_media SHARED
    native/gap/sampler.cpp native/gap/session.cpp native/gap/overlay.cpp native/gap/playback.cpp
    native/media_windows.cpp native/capabilities.cpp native/mode_probe.cpp native/mode_probe_session.cpp native/audio_opus.cpp
    native/window_input.cpp native/window_surface.cpp native/moonlight_video.cpp
    native/moonlight_bridge.cpp native/moonlight_observer.cpp
    native/upstream_ffmpeg.cpp native/upstream_sdl.cpp
    native/upstream_d3d11.cpp native/upstream_dxva2.cpp
    ${MOONLIGHT}/app/streaming/bandwidth.cpp
    ${ML_RENDERERS}/genhwaccel.cpp ${ML_RENDERERS}/swframemapper.cpp
    ${ML_RENDERERS}/pacer/pacer.cpp ${ML_RENDERERS}/pacer/dxvsyncsource.cpp
    ${MOONLIGHT}/h264bitstream/h264_stream.c ${MOONLIGHT}/h264bitstream/h264_nal.c
    ${SHADER_OUTPUT})
target_compile_features(oreach_windows_media PRIVATE cxx_std_17)
target_compile_definitions(oreach_windows_media PRIVATE SDL_MAIN_HANDLED WIN32_LEAN_AND_MEAN NOMINMAX
    Q_OS_WIN32 Q_OS_WINDOWS)
target_include_directories(oreach_windows_media PUBLIC ../../native/include PRIVATE
    native compat ${MOONLIGHT}/app ${MOONLIGHT}/h264bitstream)
target_link_libraries(oreach_windows_media PRIVATE oreach_gap_compute PkgConfig::FFMPEG PkgConfig::SDL PkgConfig::OPUS
    user32 gdi32 ole32 d3d11 dxgi d3d9 dxva2 dwmapi)
set_target_properties(oreach_windows_media PROPERTIES PREFIX "" OUTPUT_NAME "oreach_windows_media")
if(MSVC)
    target_compile_options(oreach_windows_media PRIVATE /W4 /utf-8 /EHsc)
else()
    target_compile_options(oreach_windows_media PRIVATE -Wall -Wextra -Wpedantic)
endif()
install(TARGETS oreach_windows_media RUNTIME DESTINATION native LIBRARY DESTINATION native)
install(FILES LICENSE.GPL-3.0 SOURCES.md sources.json DESTINATION licenses/windows-media)
install(DIRECTORY vendor/ DESTINATION licenses/windows-media/vendor)
install(FILES native/gap/ffmpeg-motion/COPYING.LGPLv2.1 native/gap/ffmpeg-motion/NOTICE DESTINATION licenses/windows-media/ffmpeg-motion)
option(OREACH_WINDOWS_MEDIA_TESTS "Build cloud media validation executables" OFF)
if(OREACH_WINDOWS_MEDIA_TESTS)
    enable_testing()
    add_subdirectory(${CMAKE_CURRENT_SOURCE_DIR}/../../../tests/media/windows-client ${CMAKE_CURRENT_BINARY_DIR}/tests)
endif()
