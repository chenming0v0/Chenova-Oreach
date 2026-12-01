# SPDX-License-Identifier: AGPL-3.0-only
find_package(Python3 3.10 COMPONENTS Interpreter REQUIRED)
add_test(NAME protocol-abi COMMAND "${Python3_EXECUTABLE}" "${CMAKE_CURRENT_SOURCE_DIR}/abi_harness.py" --library "$<TARGET_FILE:oreach_media_client>" --output "${CMAKE_CURRENT_BINARY_DIR}/abi-evidence.json")
set_tests_properties(protocol-abi PROPERTIES TIMEOUT 30)
set(OREACH_TEST_SUNSHINE "" CACHE FILEPATH "随包真实Sunshine")
set(OREACH_TEST_FFPROBE "" CACHE FILEPATH "随包ffprobe")
if(OREACH_TEST_SUNSHINE AND OREACH_TEST_FFPROBE)
  add_test(NAME protocol-sunshine COMMAND "${Python3_EXECUTABLE}" "${CMAKE_CURRENT_SOURCE_DIR}/sunshine_harness.py" --library "$<TARGET_FILE:oreach_media_client>" --sunshine "${OREACH_TEST_SUNSHINE}" --ffprobe "${OREACH_TEST_FFPROBE}" --output "${CMAKE_CURRENT_BINARY_DIR}/sunshine-evidence")
  set_tests_properties(protocol-sunshine PROPERTIES TIMEOUT 180 ENVIRONMENT "CI=true")
else()
  message(STATUS "protocol-sunshine尚未登记：需要随包Sunshine/ffprobe和可捕获桌面；不能计为已通过")
endif()
add_executable(oreach_protocol_client protocol_client.c)
target_include_directories(oreach_protocol_client PRIVATE "${CMAKE_CURRENT_SOURCE_DIR}/../../../engine/native/include")
target_link_libraries(oreach_protocol_client PRIVATE oreach_media_client)
add_test(NAME protocol-c-abi COMMAND oreach_protocol_client --abi)
set_tests_properties(protocol-c-abi PROPERTIES TIMEOUT 20)

# 仅测试的两份动态库；旧库刻意不导出私有重启能力，不安装到正式包。
foreach(target IN ITEMS oreach_restart_mock oreach_restart_legacy)
  add_library(${target} SHARED "${CMAKE_CURRENT_SOURCE_DIR}/cached_restart_mock.cpp")
  target_include_directories(${target} PRIVATE
    "${CMAKE_CURRENT_SOURCE_DIR}/../../../engine/native/include")
  target_link_libraries(${target} PRIVATE nlohmann_json::nlohmann_json Threads::Threads)
  set_target_properties(${target} PROPERTIES
    PREFIX "" CXX_STANDARD 17 CXX_STANDARD_REQUIRED YES)
endforeach()
target_compile_definitions(oreach_restart_legacy PRIVATE OREACH_TEST_LEGACY_ONLY=1)
