#
# Copyright 2021 The Android Open Source Project
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#      http://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing, software
# distributed under the License is distributed on an "AS IS" BASIS,
# WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
# See the License for the specific language governing permissions and
# limitations under the License.
#

# LINT.IfChange
cmake_minimum_required(VERSION 3.21.0 FATAL_ERROR)
# LINT.ThenChange(../../../build.gradle)

# Enable C++11 features.
set(CMAKE_CXX_STANDARD 11)

project(libffmpegJNI C CXX)

if(NOT DEFINED FFMPEG_SOURCE_DIR OR NOT DEFINED FFMPEG_BUILD_DIR)
    message(FATAL_ERROR "FFMPEG_SOURCE_DIR and FFMPEG_BUILD_DIR must be provided via Gradle properties.")
endif()

set(ffmpeg_source_dir "${FFMPEG_SOURCE_DIR}")
set(ffmpeg_build_dir "${FFMPEG_BUILD_DIR}/${ANDROID_ABI}")
set(ffmpeg_include_dir "${ffmpeg_source_dir}")

foreach(ffmpeg_lib avutil swresample avcodec)
    set(ffmpeg_lib_filename lib${ffmpeg_lib}.a)
    set(ffmpeg_lib_file_path ${ffmpeg_build_dir}/${ffmpeg_lib_filename})
    add_library(
            ${ffmpeg_lib}
            STATIC
            IMPORTED)
    set_target_properties(
            ${ffmpeg_lib} PROPERTIES
            IMPORTED_LOCATION
            ${ffmpeg_lib_file_path})
endforeach()

find_library(android_log_lib log)
find_library(android_lib android)
find_library(egl_lib EGL)
find_library(gles_lib GLESv2)
find_library(z_lib z)
find_library(m_lib m)
find_library(dl_lib dl)

add_library(ffmpegJNI
            SHARED
            ffmpeg_jni.cc
            ffmpeg_ahb_pool.cc
            ffmpeg_video_gl.cc
            ffmpeg_vc1_pool.cc
            ffmpeg_gop_pool.cc
            ffmpeg_vc1_sync.c
            ffmpeg_vc1_neon.cc)

# FFmpeg ships a top-level file named VERSION. On case-insensitive hosts a
# regular -I for the FFmpeg root can shadow libc++'s <version> header. Search
# the FFmpeg root only after the toolchain's system include directories.
target_compile_options(ffmpegJNI PRIVATE
                       "-O3"
                       "-idirafter"
                       "${ffmpeg_include_dir}")

if(ANDROID_ABI STREQUAL "armeabi-v7a")
    set_source_files_properties(ffmpeg_vc1_neon.cc PROPERTIES COMPILE_OPTIONS "-mfpu=neon;-marm;-fomit-frame-pointer")
    target_compile_options(ffmpegJNI PRIVATE "-flto=thin" "-fomit-frame-pointer")
    target_link_options(ffmpegJNI PRIVATE "-flto=thin" "-Wl,--lto-O3")
elseif(ANDROID_ABI STREQUAL "arm64-v8a")
    target_compile_options(ffmpegJNI PRIVATE "-flto=thin" "-fomit-frame-pointer")
    target_link_options(ffmpegJNI PRIVATE "-flto=thin" "-Wl,--lto-O3")
endif()

target_link_libraries(ffmpegJNI
                      PRIVATE ${android_lib}
                      PRIVATE ${egl_lib}
                      PRIVATE ${gles_lib}
                      PRIVATE swresample
                      PRIVATE avcodec
                      PRIVATE avutil
                      PRIVATE ${android_log_lib}
                      PRIVATE ${z_lib}
                      PRIVATE ${m_lib}
                      PRIVATE ${dl_lib})

# Additional flags needed for "arm64-v8a" from NDK 23.1.7779620 and above.
# See https://github.com/google/ExoPlayer/issues/9933#issuecomment-1029775358.
if(ANDROID_ABI STREQUAL "arm64-v8a")
    target_link_options(ffmpegJNI PRIVATE "-Wl,-Bsymbolic")
endif()

# Enable 16 KB ELF alignment.
target_link_options(ffmpegJNI
                    PRIVATE "-Wl,-z,max-page-size=16384")
