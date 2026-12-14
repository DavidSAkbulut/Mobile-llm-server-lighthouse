cmake_minimum_required(VERSION 3.22.1)
project(llm_mobile_lighthouse C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# Inference is unusably slow at -O0, so optimise the native code in debug builds too.
if(CMAKE_BUILD_TYPE STREQUAL "Debug")
    set(CMAKE_C_FLAGS_DEBUG "-O3 -DNDEBUG -g")
    set(CMAKE_CXX_FLAGS_DEBUG "-O3 -DNDEBUG -g")
endif()

# llama.cpp (git submodule). Options follow llama.cpp/docs/android.md: the NDK picks the
# CPU features per ABI, so no -march=native, and OpenMP/llamafile/OpenSSL stay off.
set(LLAMA_CPP_DIR ${CMAKE_CURRENT_SOURCE_DIR}/llama.cpp)
set(BUILD_SHARED_LIBS     OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE           OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP           OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE        OFF CACHE BOOL "" FORCE)
set(LLAMA_OPENSSL         OFF CACHE BOOL "" FORCE)
set(LLAMA_CURL            OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON    OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS     OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS     OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES  OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER    OFF CACHE BOOL "" FORCE)

add_subdirectory(${LLAMA_CPP_DIR} llama_build)

# JNI bridge, loaded by LlamaCppJni via System.loadLibrary("llm_jni")
add_library(llm_jni SHARED llama_jni.cpp)
target_link_libraries(llm_jni PRIVATE llama ggml android log)

if(CMAKE_BUILD_TYPE STREQUAL "Release")
    target_link_options(llm_jni PRIVATE -Wl,--strip-all)
endif()
