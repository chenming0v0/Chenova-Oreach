cmake_minimum_required(VERSION 3.24)
project(mttvdd_unsigned LANGUAGES CXX)
if(NOT MSVC OR NOT CMAKE_SIZEOF_VOID_P EQUAL 8)
  message(FATAL_ERROR "MSVC x64 is required")
endif()
foreach(required IN ITEMS UPSTREAM WDK SDK SDK_X64)
  if(NOT DEFINED ${required})
    message(FATAL_ERROR "Missing ${required}")
  endif()
  file(TO_CMAKE_PATH "${${required}}" normalized)
  set(${required} "${normalized}")
endforeach()
set(KIT 10.0.26100.0)
set(DRIVER "${UPSTREAM}/Virtual Display Driver (HDR)/MttVDD")
add_library(MttVDD SHARED "${DRIVER}/Driver.cpp")
target_compile_features(MttVDD PRIVATE cxx_std_17)
target_include_directories(MttVDD BEFORE PRIVATE
  "${WDK}/c/Include/wdf/umdf/2.25" "${WDK}/c/Include/${KIT}/um/iddcx/1.10"
  "${WDK}/c/Include/${KIT}/um" "${WDK}/c/Include/${KIT}/shared"
  "${SDK}/c/Include/${KIT}/um" "${SDK}/c/Include/${KIT}/shared" "${SDK}/c/Include/${KIT}/ucrt"
  "${UPSTREAM}/Common/Include")
target_compile_definitions(MttVDD PRIVATE UNICODE _UNICODE UMDF_DRIVER UMDF_USING_NTSTATUS
  UMDF_VERSION_MAJOR=2 UMDF_VERSION_MINOR=25 UMDF_MINIMUM_VERSION_REQUIRED=25
  IDDCX_VERSION_MAJOR=1 IDDCX_VERSION_MINOR=10 IDDCX_MINIMUM_VERSION_REQUIRED=3 _ATL_NO_WIN_SUPPORT)
target_compile_options(MttVDD PRIVATE /EHa /utf-8 /W3)
# 固定 NuGet 的 x64 库采用 c/um 与 c/ucrt 布局，避免退回 runner 的其他 SDK。
target_link_directories(MttVDD BEFORE PRIVATE "${SDK_X64}/c/um/x64" "${SDK_X64}/c/ucrt/x64")
target_link_libraries(MttVDD PRIVATE
  "${WDK}/c/Lib/wdf/umdf/x64/2.25/WdfDriverStubUm.lib"
  "${WDK}/c/Lib/${KIT}/um/x64/iddcx/1.10/iddcxstub.lib"
  OneCoreUAP ntdll avrt dxgi d3d11 ole32 advapi32 shlwapi xmllite)
target_link_options(MttVDD PRIVATE /INCLUDE:FxDriverEntryUm /SUBSYSTEM:WINDOWS)
set_property(TARGET MttVDD PROPERTY MSVC_RUNTIME_LIBRARY MultiThreadedDLL)
