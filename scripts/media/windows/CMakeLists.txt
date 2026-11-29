# SPDX-License-Identifier: AGPL-3.0-only
cmake_minimum_required(VERSION 3.25)
project(oreach_media_cloud LANGUAGES C CXX)
get_filename_component(OREACH_ROOT "${CMAKE_CURRENT_LIST_DIR}/../../.." ABSOLUTE)
set(CMAKE_RUNTIME_OUTPUT_DIRECTORY "${CMAKE_BINARY_DIR}/bin")
set(CMAKE_EXPORT_COMPILE_COMMANDS ON)
set(OREACH_PROTOCOL_TESTS ON CACHE BOOL "" FORCE)
set(OREACH_WINDOWS_MEDIA_TESTS ON CACHE BOOL "" FORCE)
set(CMAKE_FIND_PACKAGE_TARGETS_GLOBAL TRUE)
set(OPENSSL_USE_STATIC_LIBS TRUE)
set(CURL_USE_STATIC_LIBS TRUE)
set(EXPAT_USE_STATIC_LIBS TRUE)
enable_testing()
add_subdirectory("${OREACH_ROOT}/engine/media-client" protocol)
# MinGW默认添加lib前缀；安装接口与MSVC调用统一使用这一固定文件名。
set_target_properties(oreach_media_client PROPERTIES PREFIX "")
# Embedded的client.c直接使用curl头，必须继承固定静态库的宏与include目录。
target_link_libraries(oreach_gamestream PRIVATE CURL::libcurl)
add_subdirectory("${OREACH_ROOT}/engine/client/windows" windows)
