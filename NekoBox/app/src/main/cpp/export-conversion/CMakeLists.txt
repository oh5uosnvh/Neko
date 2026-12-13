cmake_minimum_required(VERSION 3.22)
project(group_export_js LANGUAGES C)

# MIT-licensed QuickJS 0.16.2 from the rquickjs-sys 0.14.0 source release.
# Build only the interpreter. quickjs-libc and the CLI install host capabilities.
include(FetchContent)
if(POLICY CMP0135)
    cmake_policy(SET CMP0135 NEW)
endif()
set(CONVERSION_QUICKJS_ARCHIVE
    https://static.crates.io/crates/rquickjs-sys/rquickjs-sys-0.14.0.crate
    CACHE STRING "QuickJS source release URL or local archive")
set(conversion_archive "${CONVERSION_QUICKJS_ARCHIVE}")
if(IS_ABSOLUTE "${conversion_archive}" AND conversion_archive MATCHES "\\.crate$")
    # ExternalProject selects the extractor from a local archive's extension.
    configure_file("${conversion_archive}" "${CMAKE_CURRENT_BINARY_DIR}/conversion-quickjs.tar.gz" COPYONLY)
    set(conversion_archive "${CMAKE_CURRENT_BINARY_DIR}/conversion-quickjs.tar.gz")
endif()
FetchContent_Declare(conversion_quickjs
    URL "${conversion_archive}"
    URL_HASH SHA256=cee271d0eeba64f0915b846cb7ae02e16faf3dfdffdca91731101d9d30fe3423
    DOWNLOAD_NAME rquickjs-sys-0.14.0.tar.gz
    SOURCE_SUBDIR interpreter-source-only)
FetchContent_MakeAvailable(conversion_quickjs)
set(qjs "${conversion_quickjs_SOURCE_DIR}/quickjs")

add_library(group_export_js SHARED conversion.c
    "${qjs}/quickjs.c" "${qjs}/libregexp.c" "${qjs}/libunicode.c" "${qjs}/dtoa.c")
target_include_directories(group_export_js PRIVATE "${qjs}")
target_compile_definitions(group_export_js PRIVATE _GNU_SOURCE NDEBUG)
set_target_properties(group_export_js PROPERTIES C_STANDARD 11 C_VISIBILITY_PRESET hidden)
find_package(Threads REQUIRED)
target_link_libraries(group_export_js PRIVATE m Threads::Threads)

if(ANDROID)
    target_link_options(group_export_js PRIVATE "-Wl,-z,max-page-size=16384")
else()
    find_package(JNI REQUIRED)
    target_include_directories(group_export_js PRIVATE ${JNI_INCLUDE_DIRS})
endif()
