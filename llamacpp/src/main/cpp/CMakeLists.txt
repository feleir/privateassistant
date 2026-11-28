# libpa_llama.so: the JNI bridge (pa_llama.c) with llama.cpp compiled in statically, CPU only, arm64-v8a.
# Modelled on llama.cpp's examples/llama.android (lib/src/main/cpp/CMakeLists.txt), with these differences:
#   - llama.cpp comes from the pinned release tarball (or LLAMA_CPP_SRC), not a checkout around this file;
#   - one library, no dynamic CPU variants (GGML_BACKEND_DL OFF): built for this tablet's cores
#     (armv8.2-a + dotprod + fp16, no i8mm), the variant the official build picked on the tablet;
#   - no OpenMP and no KleidiAI, as in the official Android release build the measurements used;
#   - no llama-common: the bridge is plain C on llama.h, so the C++ helpers and their size stay out.
cmake_minimum_required(VERSION 3.22.1)
project(pa_llama C CXX)

set(CMAKE_C_STANDARD 11)
set(CMAKE_CXX_STANDARD 17)

# The pin is a plain variable, not a cache entry: a cache entry keeps the value of the first configure, so an existing
# .cxx directory would go on building the old tag after the pin moves. (v1.1.0 is the same commit as build b12774.)
set(LLAMA_CPP_TAG "v1.1.0")
set(LLAMA_CPP_SHA256 "370603b8d973f4c02cd68ff2b815859c0f71878a57075cf2758015ceb7fc7990") # SHA-256 of the tag's tarball
set(LLAMA_CPP_SRC "" CACHE PATH "llama.cpp source at LLAMA_CPP_TAG (empty: download the tarball)")
set(PA_CPU_ARCH "armv8.2-a+dotprod+fp16" CACHE STRING "GGML_CPU_ARM_ARCH")

set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_APP OFF CACHE BOOL "" FORCE)
set(LLAMA_OPENSSL OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_BACKEND_DL OFF CACHE BOOL "" FORCE)
set(GGML_CPU_ALL_VARIANTS OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_CPU_KLEIDIAI OFF CACHE BOOL "" FORCE)
set(GGML_CPU_REPACK ON CACHE BOOL "" FORCE)
set(GGML_CPU_ARM_ARCH "${PA_CPU_ARCH}" CACHE STRING "" FORCE)

if(LLAMA_CPP_SRC)
    set(llama_cpp_SOURCE_DIR "${LLAMA_CPP_SRC}")
else()
    include(FetchContent)
    FetchContent_Declare(llama_cpp
        URL "https://github.com/ggml-org/llama.cpp/archive/refs/tags/${LLAMA_CPP_TAG}.tar.gz"
        URL_HASH "SHA256=${LLAMA_CPP_SHA256}")
    FetchContent_GetProperties(llama_cpp)
    if(NOT llama_cpp_POPULATED)
        FetchContent_Populate(llama_cpp)
    endif()
endif()
add_subdirectory("${llama_cpp_SOURCE_DIR}" build-llama EXCLUDE_FROM_ALL)

add_library(pa_llama SHARED pa_llama.c)
target_link_libraries(pa_llama PRIVATE llama ggml log)
# Only the JNI entry points are exported; the rest of llama.cpp is internal to this library.
target_compile_options(pa_llama PRIVATE -fvisibility=hidden)
target_link_options(pa_llama PRIVATE -Wl,--exclude-libs,ALL -Wl,--gc-sections -Wl,-z,max-page-size=16384)
