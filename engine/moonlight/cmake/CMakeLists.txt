cmake_minimum_required(VERSION 3.20)
project(mofo_moonlight_build LANGUAGES C)

# 上游 enet/common-c 的 cmake_minimum_required 低于 3.5，CMake 4 需要兼容下限
set(CMAKE_POLICY_VERSION_MINIMUM 3.10)

if(NOT DEFINED MOONLIGHT_COMMON_DIR)
    message(FATAL_ERROR "MOONLIGHT_COMMON_DIR 未设置")
endif()

set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(ENABLE_TESTING OFF CACHE BOOL "" FORCE)
set(ENABLE_PROGRAMS OFF CACHE BOOL "" FORCE)
set(MBEDTLS_FATAL_WARNINGS OFF CACHE BOOL "" FORCE)

if(NOT DEFINED MOONLIGHT_MBEDTLS_DIR)
    message(FATAL_ERROR "MOONLIGHT_MBEDTLS_DIR 未设置")
endif()

option(MOONLIGHT_USE_OPENSSL "使用 OpenSSL 而不是 mbedTLS" OFF)

if(MOONLIGHT_USE_OPENSSL)
    find_package(OpenSSL 1.0.2 REQUIRED)
    set(USE_MBEDTLS OFF CACHE BOOL "" FORCE)
else()
    add_subdirectory(${MOONLIGHT_MBEDTLS_DIR} ${CMAKE_BINARY_DIR}/mbedtls)
    set(USE_MBEDTLS ON CACHE BOOL "" FORCE)
endif()

add_subdirectory(${MOONLIGHT_COMMON_DIR} ${CMAKE_BINARY_DIR}/moonlight-common-c)
