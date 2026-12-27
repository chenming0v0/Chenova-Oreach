# SPDX-License-Identifier: GPL-3.0-only
cmake_minimum_required(VERSION 3.24)
project(oreach_gap_backend_check LANGUAGES CXX)
add_subdirectory(../../../../engine/client/windows/native/gap gap-compute)
add_executable(gap_backend_check backend_check.cpp)
target_link_libraries(gap_backend_check PRIVATE oreach_gap_compute)
if(MSVC)
    target_compile_options(gap_backend_check PRIVATE /utf-8 /EHsc)
endif()
