# SPDX-License-Identifier: AGPL-3.0-only
add_library(oreach_android_media_test SHARED fixture_jni.cpp observation_fixture_jni.cpp)
target_compile_features(oreach_android_media_test PRIVATE cxx_std_17)
target_include_directories(oreach_android_media_test PRIVATE ../../../engine/native/include)
target_link_libraries(oreach_android_media_test PRIVATE oreach_android_media android)
target_link_options(oreach_android_media_test PRIVATE "-Wl,-z,max-page-size=16384" "-Wl,-z,common-page-size=16384")
