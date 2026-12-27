# SPDX-License-Identifier: AGPL-3.0-only
cmake_minimum_required(VERSION 3.25)
project(oreach_android_host LANGUAGES C CXX)
if(NOT ANDROID OR NOT CMAKE_SIZEOF_VOID_P EQUAL 8)
    message(FATAL_ERROR "Android host requires an NDK arm64-v8a/x86_64 toolchain")
endif()
set(CMAKE_CXX_STANDARD 23)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
set(CMAKE_EXPORT_COMPILE_COMMANDS ON)
file(STRINGS "${CMAKE_ANDROID_NDK}/source.properties" OREACH_NDK_REVISION REGEX "^Pkg.Revision")
if(NOT OREACH_NDK_REVISION MATCHES "28\\.2\\.13676358")
    message(FATAL_ERROR "Android host requires the shared NDK 28.2.13676358")
endif()
find_package(Python3 REQUIRED COMPONENTS Interpreter)
# 所有路径由构建 owner 从固定 lock 的 Android 依赖树传入；不自动拉取浮动依赖。
foreach(variable IN ITEMS OREACH_SUNSHINE_SOURCE_DIR OREACH_SUNSHINE_COMMON_C_DIR
        OREACH_NANORS_DIR OREACH_SIMPLE_WEB_SERVER_DIR OREACH_SUNSHINE_ENET_INCLUDE_DIR
        OREACH_SUNSHINE_ENET_LIBRARY OREACH_FFMPEG_INCLUDE_DIR)
    if(NOT EXISTS "${${variable}}")
        message(FATAL_ERROR "Missing fixed Android dependency: ${variable}")
    endif()
endforeach()
get_filename_component(OREACH_REPO "${CMAKE_CURRENT_SOURCE_DIR}/../../.." ABSOLUTE)
if(OREACH_PREPARED_ANDROID_SUNSHINE)
    # Beta 构建入口已将本版补丁应用到归档中的 Android 适配源码。
    set(OREACH_SUNSHINE_PATCHED "${OREACH_PREPARED_ANDROID_SUNSHINE}")
else()
    set(OREACH_SUNSHINE_PATCHED "${CMAKE_CURRENT_BINARY_DIR}/sunshine-android")
    execute_process(COMMAND "${Python3_EXECUTABLE}" "${CMAKE_CURRENT_SOURCE_DIR}/stage_upstream.py"
        --source "${OREACH_SUNSHINE_SOURCE_DIR}" --output "${OREACH_SUNSHINE_PATCHED}"
        --patches "${OREACH_REPO}/third_party/media/patches/sunshine-android"
        COMMAND_ERROR_IS_FATAL ANY)
endif()
# 上游头使用仓库名作 include 前缀，复制固定头树，禁止 client common-c 进入此目录。
file(COPY "${OREACH_SUNSHINE_COMMON_C_DIR}/src" DESTINATION "${CMAKE_CURRENT_BINARY_DIR}/include/moonlight-common-c")
file(MAKE_DIRECTORY "${CMAKE_CURRENT_BINARY_DIR}/include/Simple-Web-Server")
file(GLOB web_headers "${OREACH_SIMPLE_WEB_SERVER_DIR}/*.hpp")
file(COPY ${web_headers} DESTINATION "${CMAKE_CURRENT_BINARY_DIR}/include/Simple-Web-Server")
set(Boost_USE_STATIC_LIBS ON)
set(OPENSSL_USE_STATIC_LIBS TRUE)
find_package(Boost 1.92 CONFIG REQUIRED COMPONENTS log log_setup filesystem thread chrono atomic date_time
    asio process property_tree format endian uuid)
find_package(OpenSSL 3.5 REQUIRED)
find_package(CURL CONFIG REQUIRED)
find_package(Threads REQUIRED)
find_package(nlohmann_json CONFIG REQUIRED)
find_path(OPUS_INCLUDE_DIR opus/opus_multistream.h REQUIRED)
find_library(OPUS_LIBRARY opus REQUIRED)
foreach(archive IN ITEMS "${OREACH_SUNSHINE_ENET_LIBRARY}" "${OPUS_LIBRARY}")
    if(NOT archive MATCHES "\\.a$")
        message(FATAL_ERROR "Host dependencies must be static PIC archives: ${archive}")
    endif()
endforeach()
include(native/source-manifest.cmake)
add_library(oreach_android_host SHARED ${OREACH_SUNSHINE_CORE_SOURCES} ${OREACH_ANDROID_HOST_SOURCES} native/stream_change.cpp)
target_include_directories(oreach_android_host PRIVATE native "${CMAKE_CURRENT_SOURCE_DIR}/../../native/include"
    "${OREACH_SUNSHINE_PATCHED}" "${OREACH_SUNSHINE_PATCHED}/src"
    "${OREACH_SUNSHINE_PATCHED}/third-party" "${CMAKE_CURRENT_BINARY_DIR}/include"
    "${OREACH_SUNSHINE_ENET_INCLUDE_DIR}" "${OREACH_NANORS_DIR}" "${OREACH_NANORS_DIR}/deps/obl"
    "${OREACH_FFMPEG_INCLUDE_DIR}" "${OPUS_INCLUDE_DIR}")
target_compile_definitions(oreach_android_host PRIVATE OREACH_ANDROID_HOST=1 SUNSHINE_TRAY=0
    HAVE_OPENSSL
    SUNSHINE_PLATFORM="android" SUNSHINE_ASSETS_DIR="." SUNSHINE_PUBLISHER_NAME="Oreach" SUNSHINE_PUBLISHER_WEBSITE="https://github.com/chenming0v0"
    SUNSHINE_PUBLISHER_ISSUE_URL="https://github.com/chenming0v0/Chenova-Oreach/issues")
target_compile_options(oreach_android_host PRIVATE -fvisibility=hidden -ffunction-sections -fdata-sections
    "$<$<COMPILE_LANGUAGE:CXX>:-fvisibility-inlines-hidden;-fexperimental-library>")
target_link_libraries(oreach_android_host PRIVATE Boost::log Boost::log_setup Boost::filesystem Boost::thread
    Boost::chrono Boost::atomic Boost::date_time Boost::asio Boost::process Boost::property_tree Boost::format
    Boost::endian Boost::uuid Threads::Threads OpenSSL::SSL OpenSSL::Crypto CURL::libcurl
    nlohmann_json::nlohmann_json "${OREACH_SUNSHINE_ENET_LIBRARY}" "${OPUS_LIBRARY}" android log m)
# NDK r28的jthread/stop_token由官方实验运行库提供，随同一NDK链接。
target_link_options(oreach_android_host PRIVATE -fexperimental-library -Wl,--no-undefined -Wl,-Bsymbolic
    -Wl,--exclude-libs,ALL -Wl,--gc-sections -Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384
    "-Wl,-Map=${CMAKE_CURRENT_BINARY_DIR}/host-link.map"
    "-Wl,--version-script=${CMAKE_CURRENT_SOURCE_DIR}/native/export.map")
set_target_properties(oreach_android_host PROPERTIES LINK_DEPENDS "${CMAKE_CURRENT_SOURCE_DIR}/native/export.map")
install(TARGETS oreach_android_host LIBRARY DESTINATION lib)
