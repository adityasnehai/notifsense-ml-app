cmake_minimum_required(VERSION 3.22.1)
project(notifsense_llama LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(LLAMA_VENDOR_DIR "${CMAKE_CURRENT_SOURCE_DIR}/third_party/llama.cpp")
if (EXISTS "${LLAMA_VENDOR_DIR}/CMakeLists.txt")
    message(STATUS "Using vendored llama.cpp from ${LLAMA_VENDOR_DIR}")
    # Build only the core library for Android app embedding.
    set(BUILD_SHARED_LIBS OFF CACHE BOOL "Build llama/ggml as static libs" FORCE)
    set(LLAMA_BUILD_COMMON OFF CACHE BOOL "" FORCE)
    set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
    set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
    set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
    set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
    set(LLAMA_OPENSSL OFF CACHE BOOL "" FORCE)
    set(GGML_BUILD_TESTS OFF CACHE BOOL "" FORCE)
    set(GGML_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
    set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
    set(GGML_BACKEND_DL OFF CACHE BOOL "" FORCE)
    set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
    add_subdirectory("${LLAMA_VENDOR_DIR}" "${CMAKE_BINARY_DIR}/vendor_llama")
else()
    message(WARNING "llama.cpp vendor dir missing; building JNI placeholder backend.")
endif()

add_library(
    notifsense_llama
    SHARED
    llama_jni.cpp
)

if (TARGET llama)
    target_compile_definitions(notifsense_llama PRIVATE NOTIFSENSE_USE_LLAMA=1)
    target_include_directories(notifsense_llama PRIVATE "${LLAMA_VENDOR_DIR}/include")
    target_link_libraries(notifsense_llama PRIVATE llama)
endif()

find_library(log-lib log)
find_library(android-lib android)
target_link_libraries(
    notifsense_llama
    PRIVATE
    ${android-lib}
    ${log-lib}
)
