# SPDX-License-Identifier: AGPL-3.0-only
cmake_minimum_required(VERSION 3.22.1)
project(oreach_app_registry LANGUAGES CXX)
add_library(oreach_app_registry SHARED registry_jni.cpp)
target_compile_features(oreach_app_registry PRIVATE cxx_std_17)
target_include_directories(oreach_app_registry PRIVATE ../../../../engine/native/include)
target_link_libraries(oreach_app_registry PRIVATE dl)
target_compile_options(oreach_app_registry PRIVATE -fvisibility=hidden -Wall -Wextra -Werror)
target_link_options(oreach_app_registry PRIVATE -Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384 -Wl,--no-undefined)
