cmake_minimum_required(VERSION 3.22.1)
project(mediapro_whisper CXX C)

# Built under target name 'mediapro_whisper' to preserve System.loadLibrary("mediapro_whisper")
# in SherpaSourceSeparationNativeBridge and CI packaging checks without bundling whisper.cpp.
add_library(mediapro_whisper SHARED
        ${CMAKE_CURRENT_SOURCE_DIR}/mediapro_source_sep_jni.cpp
        ${CMAKE_CURRENT_SOURCE_DIR}/mediapro_voice_denoise_jni.cpp
        ${CMAKE_CURRENT_SOURCE_DIR}/mediapro_pitch_shift_jni.cpp
        ${CMAKE_CURRENT_SOURCE_DIR}/mediapro_ink_stroke_jni.cpp
        ${CMAKE_CURRENT_SOURCE_DIR}/mediapro_auto_cutout_jni.cpp
        ${CMAKE_CURRENT_SOURCE_DIR}/mediapro_depth_blur_jni.cpp)
set_target_properties(mediapro_whisper PROPERTIES CXX_STANDARD 17 CXX_STANDARD_REQUIRED ON)
target_link_libraries(mediapro_whisper PRIVATE log dl)
target_compile_options(mediapro_whisper PRIVATE -O3)

# 16 KB ELF page alignment (required for Android 15+ devices with 16 KB memory pages).
target_link_options(mediapro_whisper PRIVATE
        "-Wl,-z,max-page-size=16384"
        "-Wl,-z,common-page-size=16384")
