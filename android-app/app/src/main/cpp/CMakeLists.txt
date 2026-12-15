cmake_minimum_required(VERSION 3.22.1)
project(llm_mobile_lighthouse C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# Inference is unusably slow at -O0, so optimise the native code in debug builds too.
if(CMAKE_BUILD_TYPE STREQUAL "Debug")
    set(CMAKE_C_FLAGS_DEBUG "-O3 -DNDEBUG -g")
    set(CMAKE_CXX_FLAGS_DEBUG "-O3 -DNDEBUG -g")
endif()

# ggml embeds __FILE__ in its assert messages; without this the builder's absolute path
# (user name included) would end up in the shipped library. Set in CMAKE_*_FLAGS rather
# than add_compile_options so the nested Shaderc build gets it too.
get_filename_component(LIGHTHOUSE_REPO_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/../../../../.." ABSOLUTE)
# Quoted, so a checkout under a path with spaces (C:/Users/First Last/...) still works.
set(CMAKE_C_FLAGS "${CMAKE_C_FLAGS} \"-ffile-prefix-map=${LIGHTHOUSE_REPO_ROOT}/=lighthouse/\"")
set(CMAKE_CXX_FLAGS "${CMAKE_CXX_FLAGS} \"-ffile-prefix-map=${LIGHTHOUSE_REPO_ROOT}/=lighthouse/\"")

# llama.cpp (git submodule). Options follow llama.cpp/docs/android.md: the NDK picks the
# CPU features per ABI, so no -march=native, and OpenMP/llamafile/OpenSSL stay off.
set(LLAMA_CPP_DIR ${CMAKE_CURRENT_SOURCE_DIR}/llama.cpp)
# The CPU code is built in several variants (plain ARMv8, +dotprod, +fp16, +i8mm, ARMv9 ...);
# at startup ggml checks the CPU's features (getauxval) and loads the fastest one it supports,
# so new phones get dotprod/i8mm and old ones still run. This needs shared libraries.
set(BUILD_SHARED_LIBS     ON  CACHE BOOL "" FORCE)
set(GGML_BACKEND_DL       ON  CACHE BOOL "" FORCE)
set(GGML_CPU_ALL_VARIANTS ON  CACHE BOOL "" FORCE)
set(GGML_NATIVE           OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP           OFF CACHE BOOL "" FORCE)
# RPC backend: lets a model's layers run on other phones of the mesh (layer split). The app
# only ever points it at 127.0.0.1 ends of its own TLS tunnels; ggml-rpc has no security itself.
set(GGML_RPC              ON  CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE        OFF CACHE BOOL "" FORCE)
set(LLAMA_OPENSSL         OFF CACHE BOOL "" FORCE)
set(LLAMA_CURL            OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON    OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS     OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS     OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES  OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER    OFF CACHE BOOL "" FORCE)

# Vulkan GPU backend. ggml-vulkan loads every Vulkan function at runtime (dynamic dispatch),
# so it links against the NDK's libvulkan stub but needs newer headers than the NDK ships:
# those come from the Vulkan-Headers submodule. Turn off with -DLIGHTHOUSE_VULKAN=OFF.
option(LIGHTHOUSE_VULKAN "Build the llama.cpp Vulkan backend" ON)
if(LIGHTHOUSE_VULKAN)
    find_library(ANDROID_VULKAN_LIB vulkan REQUIRED)
    set(GGML_VULKAN ON CACHE BOOL "" FORCE)
    set(Vulkan_INCLUDE_DIR ${CMAKE_CURRENT_SOURCE_DIR}/Vulkan-Headers/include CACHE PATH "" FORCE)
    set(Vulkan_LIBRARY ${ANDROID_VULKAN_LIB} CACHE FILEPATH "" FORCE)
    # vulkan-shaders-gen is built for and run on the build machine, in a nested CMake project
    # that does not inherit our Ninja (the SDK's, not on PATH) or a host compiler. Hand it a
    # toolchain file with both: MSVC on Windows, gcc/clang elsewhere.
    set(_host_toolchain ${CMAKE_BINARY_DIR}/lighthouse-host-toolchain.cmake)
    file(TO_CMAKE_PATH "${CMAKE_MAKE_PROGRAM}" _make_program)
    set(_content "set(CMAKE_MAKE_PROGRAM \"${_make_program}\" CACHE FILEPATH \"\" FORCE)\n")
    if(CMAKE_HOST_WIN32)
        string(APPEND _content "include(\"${CMAKE_CURRENT_SOURCE_DIR}/cmake/host-msvc.cmake\")\n")
    else()
        find_program(_host_cc NAMES clang gcc cc NO_CMAKE_FIND_ROOT_PATH REQUIRED)
        find_program(_host_cxx NAMES clang++ g++ c++ NO_CMAKE_FIND_ROOT_PATH REQUIRED)
        string(APPEND _content "set(CMAKE_C_COMPILER \"${_host_cc}\")\nset(CMAKE_CXX_COMPILER \"${_host_cxx}\")\n")
    endif()
    file(WRITE ${_host_toolchain} "${_content}")
    set(GGML_VULKAN_SHADERS_GEN_TOOLCHAIN ${_host_toolchain} CACHE FILEPATH "" FORCE)
endif()

# OpenCL GPU backend, for Adreno GPUs (Qualcomm writes its kernels). It works on drivers that
# only report Vulkan 1.1, which ggml-vulkan cannot use. Headers and the ICD loader come from
# the Khronos submodules; the loader is only linked against (it gives libggml-opencl.so its
# "libOpenCL.so" dependency) and is left out of the APK: on the phone the vendor's
# /vendor/lib64/libOpenCL.so is loaded (declared in the manifest). Without one, the OpenCL
# backend simply does not load. Turn off with -DLIGHTHOUSE_OPENCL=OFF.
option(LIGHTHOUSE_OPENCL "Build the llama.cpp OpenCL backend" ON)
if(LIGHTHOUSE_OPENCL)
    set(_cl_headers ${CMAKE_CURRENT_SOURCE_DIR}/OpenCL-Headers)
    set(OPENCL_ICD_LOADER_HEADERS_DIR ${_cl_headers} CACHE PATH "" FORCE)
    set(OPENCL_ICD_LOADER_BUILD_TESTING OFF CACHE BOOL "" FORCE)
    set(ENABLE_OPENCL_LAYERS OFF CACHE BOOL "" FORCE)
    set(BUILD_TESTING OFF CACHE BOOL "" FORCE)
    add_subdirectory(${CMAKE_CURRENT_SOURCE_DIR}/OpenCL-ICD-Loader opencl_loader_build EXCLUDE_FROM_ALL)
    # Its version script is passed unquoted and breaks under a path with spaces. It only
    # trims the exports, and this library is never shipped, so drop it.
    set_target_properties(OpenCL PROPERTIES LINK_FLAGS "")
    set(OpenCL_INCLUDE_DIR ${_cl_headers} CACHE PATH "" FORCE)
    set(OpenCL_LIBRARY OpenCL CACHE STRING "" FORCE)
    set(GGML_OPENCL ON CACHE BOOL "" FORCE)
    set(GGML_OPENCL_EMBED_KERNELS ON CACHE BOOL "" FORCE)
    set(GGML_OPENCL_USE_ADRENO_KERNELS ON CACHE BOOL "" FORCE)
    # The precompiled kernel library is published for Windows on ARM only.
    set(GGML_OPENCL_USE_ADRENO_BIN_KERNELS OFF CACHE BOOL "" FORCE)
    set(GGML_OPENCL_ADRENO_BIN_KERNELS_FETCH OFF CACHE BOOL "" FORCE)
    option(LIGHTHOUSE_CL_PROFILING "Time every OpenCL kernel (measuring builds only)" OFF)
    set(GGML_OPENCL_PROFILING ${LIGHTHOUSE_CL_PROFILING} CACHE BOOL "" FORCE)
    if (LIGHTHOUSE_CL_PROFILING)
        add_compile_definitions(LIGHTHOUSE_CL_PROFILING)
    endif()
endif()

# Under a path with spaces CMake calls clang++ by its 8.3 short name (CLANG_~1.EXE); clang then
# links as plain C and leaves out the C++ library. Name it for every library (llama, ggml, the
# CPU variants); harmless when clang++ adds it too.
if(ANDROID_STL STREQUAL "c++_shared")
    set(CMAKE_CXX_STANDARD_LIBRARIES "${CMAKE_CXX_STANDARD_LIBRARIES} -lc++_shared")
endif()

add_subdirectory(${LLAMA_CPP_DIR} llama_build)

# JNI bridge, loaded by LlamaCppJni via System.loadLibrary("llm_jni")
add_library(llm_jni SHARED llama_jni.cpp speculative.cpp draft_gate.cpp)
target_link_libraries(llm_jni PRIVATE llama ggml android log)
if(LIGHTHOUSE_VULKAN)
    # llama_jni.cpp asks Vulkan for each GPU's API version before letting ggml use it.
    target_compile_definitions(llm_jni PRIVATE LIGHTHOUSE_VULKAN)
    target_include_directories(llm_jni PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/Vulkan-Headers/include)
    target_link_libraries(llm_jni PRIVATE ${ANDROID_VULKAN_LIB})
endif()

if(CMAKE_BUILD_TYPE STREQUAL "Release")
    target_link_options(llm_jni PRIVATE -Wl,--strip-all)
endif()
