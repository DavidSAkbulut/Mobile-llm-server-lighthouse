# Host toolchain for llama.cpp's vulkan-shaders-gen when the Android build runs on Windows.
# Finds Visual Studio (Build Tools) and the Windows SDK itself, so no Developer Command
# Prompt is needed: Gradle and Android Studio start CMake with a plain environment.
set(CMAKE_SYSTEM_NAME Windows)

set(_vswhere "C:/Program Files (x86)/Microsoft Visual Studio/Installer/vswhere.exe")
if(NOT EXISTS "${_vswhere}")
    message(FATAL_ERROR "Vulkan build on Windows needs Visual Studio or Build Tools with the C++ workload (vswhere.exe not found).")
endif()
execute_process(
    COMMAND "${_vswhere}" -latest -products * -requires Microsoft.VisualStudio.Component.VC.Tools.x86.x64 -property installationPath
    OUTPUT_VARIABLE _vs OUTPUT_STRIP_TRAILING_WHITESPACE)
if(NOT _vs)
    message(FATAL_ERROR "No Visual Studio installation with the C++ x64 tools was found.")
endif()
file(TO_CMAKE_PATH "${_vs}" _vs)
file(READ "${_vs}/VC/Auxiliary/Build/Microsoft.VCToolsVersion.default.txt" _msvc_ver)
string(STRIP "${_msvc_ver}" _msvc_ver)
set(_msvc "${_vs}/VC/Tools/MSVC/${_msvc_ver}")

set(_kits "C:/Program Files (x86)/Windows Kits/10")
file(GLOB _sdk_versions LIST_DIRECTORIES true RELATIVE "${_kits}/Include" "${_kits}/Include/10.*")
list(SORT _sdk_versions COMPARE NATURAL ORDER DESCENDING)
list(GET _sdk_versions 0 _sdk)
if(NOT _sdk)
    message(FATAL_ERROR "No Windows 10/11 SDK found under ${_kits}.")
endif()

set(CMAKE_C_COMPILER   "${_msvc}/bin/Hostx64/x64/cl.exe")
set(CMAKE_CXX_COMPILER "${_msvc}/bin/Hostx64/x64/cl.exe")
set(CMAKE_LINKER       "${_msvc}/bin/Hostx64/x64/link.exe")
set(CMAKE_AR           "${_msvc}/bin/Hostx64/x64/lib.exe")
set(CMAKE_MT           "${_kits}/bin/${_sdk}/x64/mt.exe")
set(CMAKE_RC_COMPILER  "${_kits}/bin/${_sdk}/x64/rc.exe")

set(_inc "${_msvc}/include" "${_kits}/Include/${_sdk}/ucrt" "${_kits}/Include/${_sdk}/um" "${_kits}/Include/${_sdk}/shared")
set(CMAKE_C_STANDARD_INCLUDE_DIRECTORIES   ${_inc})
set(CMAKE_CXX_STANDARD_INCLUDE_DIRECTORIES ${_inc})
set(CMAKE_RC_STANDARD_INCLUDE_DIRECTORIES  ${_inc})

foreach(_lib "${_msvc}/lib/x64" "${_kits}/Lib/${_sdk}/ucrt/x64" "${_kits}/Lib/${_sdk}/um/x64")
    string(APPEND CMAKE_EXE_LINKER_FLAGS_INIT " /LIBPATH:\"${_lib}\"")
    string(APPEND CMAKE_SHARED_LINKER_FLAGS_INIT " /LIBPATH:\"${_lib}\"")
endforeach()
