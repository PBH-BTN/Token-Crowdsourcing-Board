cmake_minimum_required(VERSION 3.18)
project(biglybt_sdk VERSION 0.1.0 LANGUAGES CXX)

include(FetchContent)
if(POLICY CMP0135)
    cmake_policy(SET CMP0135 NEW)
endif()

# Prefer packaged dependencies. The pinned fallback only needs HTTP on loopback.
find_package(nlohmann_json 3.11 CONFIG QUIET)
if(NOT TARGET nlohmann_json::nlohmann_json)
    FetchContent_Declare(nlohmann_json
        URL https://codeload.github.com/nlohmann/json/tar.gz/refs/tags/v3.12.0
        URL_HASH SHA256=4b92eb0c06d10683f7447ce9406cb97cd4b453be18d7279320f7b2f025c10187)
    FetchContent_MakeAvailable(nlohmann_json)
endif()
find_package(httplib 0.20.1 CONFIG QUIET)
if(NOT TARGET httplib::httplib)
    set(HTTPLIB_USE_OPENSSL_IF_AVAILABLE OFF)
    set(HTTPLIB_USE_ZLIB_IF_AVAILABLE OFF)
    set(HTTPLIB_USE_BROTLI_IF_AVAILABLE OFF)
    set(HTTPLIB_USE_ZSTD_IF_AVAILABLE OFF)
    set(HTTPLIB_INSTALL OFF)
    FetchContent_Declare(httplib
        URL https://codeload.github.com/yhirose/cpp-httplib/tar.gz/refs/tags/v0.20.1
        URL_HASH SHA256=b74b1c2c150be2841eba80192f64d93e9a6711985b3ae8aaa1a9cec4863d1dd9)
    FetchContent_MakeAvailable(httplib)
endif()

add_library(biglybt_sdk STATIC src/sdk.cpp)
add_library(biglybt::sdk ALIAS biglybt_sdk)
target_include_directories(biglybt_sdk PUBLIC include)
target_compile_features(biglybt_sdk PUBLIC cxx_std_17)
target_link_libraries(biglybt_sdk PRIVATE nlohmann_json::nlohmann_json httplib::httplib)
if(MSVC)
    target_compile_options(biglybt_sdk PRIVATE /utf-8 /bigobj)
endif()

if(CMAKE_SOURCE_DIR STREQUAL CMAKE_CURRENT_SOURCE_DIR)
    add_executable(interop-cpp examples/interop.cpp)
    target_link_libraries(interop-cpp PRIVATE biglybt::sdk nlohmann_json::nlohmann_json)
    if(MSVC)
        target_compile_options(interop-cpp PRIVATE /utf-8)
    endif()
    enable_testing()
    add_executable(sdk-test tests/sdk.cpp)
    target_link_libraries(sdk-test PRIVATE biglybt::sdk)
    add_test(NAME sdk-test COMMAND sdk-test)
endif()
