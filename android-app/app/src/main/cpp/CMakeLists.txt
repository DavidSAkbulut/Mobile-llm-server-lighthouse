cmake_minimum_required(VERSION 3.22.1)
project(llm_mobile_lighthouse)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# llama.cpp source directory (added as git submodule)
set(LLAMA_CPP_DIR ${CMAKE_SOURCE_DIR}/llama.cpp)

# llama.cpp build options for Android/mobile
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(LLAMA_NATIVE OFF CACHE BOOL "" FORCE)

# Enable NEON SIMD for ARM (available on all modern Android devices)
set(GGML_NEON ON CACHE BOOL "" FORCE)

# GPU backends — enabled per ABI via Gradle config
if(DEFINED GGML_VULKAN AND GGML_VULKAN)
    find_library(VULKAN_LIB vulkan)
endif()

add_subdirectory(${LLAMA_CPP_DIR} llama_build)

# JNI bridge shared library
add_library(llm_jni SHARED llama_jni.cpp)

target_include_directories(llm_jni PRIVATE
    ${LLAMA_CPP_DIR}/include
    ${LLAMA_CPP_DIR}/ggml/include
)

target_link_libraries(llm_jni
    llama
    ggml
    android
    log
)

# Strip debug symbols in Release
if(CMAKE_BUILD_TYPE STREQUAL "Release")
    target_link_options(llm_jni PRIVATE -Wl,--strip-all)
endif()
