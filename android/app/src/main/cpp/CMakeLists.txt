cmake_minimum_required(VERSION 3.22)
project(mbrowser_offline_llm LANGUAGES C CXX)

set(CMAKE_POSITION_INDEPENDENT_CODE ON)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_IS_DEV OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_APP OFF CACHE BOOL "" FORCE)
set(LLAMA_OPENSSL OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(llama_version "0.1.155")
set(llama_sha256 "d59ed2a770245cf16526a8643c79872701fc6115556e5d8e675d9248752a1394")
set(llama_dependency_dir "${CMAKE_CURRENT_SOURCE_DIR}/../../../build/offline-llama/${llama_version}")
set(llama_sources "${llama_dependency_dir}/llama-cpp-sys-2-${llama_version}/llama.cpp")
file(MAKE_DIRECTORY "${llama_dependency_dir}")
file(LOCK "${llama_dependency_dir}/source.lock" TIMEOUT 240)
if(NOT EXISTS "${llama_dependency_dir}/extracted-${llama_sha256}")
    if(MBROWSER_LLAMA_ARCHIVE)
        set(archive "${MBROWSER_LLAMA_ARCHIVE}")
    else()
        set(archive "${llama_dependency_dir}/llama-sources.crate")
        file(DOWNLOAD "https://static.crates.io/crates/llama-cpp-sys-2/llama-cpp-sys-2-${llama_version}.crate"
            "${archive}" EXPECTED_HASH "SHA256=${llama_sha256}" TLS_VERIFY ON TIMEOUT 180)
    endif()
    file(SHA256 "${archive}" archive_sha256)
    if(NOT archive_sha256 STREQUAL llama_sha256)
        message(FATAL_ERROR "The llama.cpp source archive checksum is invalid")
    endif()
    file(ARCHIVE_EXTRACT INPUT "${archive}" DESTINATION "${llama_dependency_dir}")
    file(TOUCH "${llama_dependency_dir}/extracted-${llama_sha256}")
endif()
configure_file("${CMAKE_CURRENT_SOURCE_DIR}/../assets/licenses/llama.cpp.txt" "${llama_sources}/LICENSE" COPYONLY)
file(LOCK "${llama_dependency_dir}/source.lock" RELEASE)
add_subdirectory("${llama_sources}" "${CMAKE_CURRENT_BINARY_DIR}/llama")

foreach(target llama ggml-base ggml-cpu)
    target_compile_options(${target} PRIVATE
        "$<$<CONFIG:Debug>:-O2>"
        "$<$<NOT:$<CONFIG:Debug>>:-O3>"
        -ffunction-sections
        -fdata-sections
        -fvisibility=hidden
        -fvisibility-inlines-hidden
    )
endforeach()
add_library(mbrowser_offline_llm SHARED offline_llm.cpp offline_llm_session.cpp offline_llm_inference.cpp)
target_link_libraries(mbrowser_offline_llm PRIVATE llama)
target_compile_options(mbrowser_offline_llm PRIVATE
    "$<$<CONFIG:Debug>:-O2>"
    "$<$<NOT:$<CONFIG:Debug>>:-O3>"
    -ffunction-sections
    -fdata-sections
    -fvisibility=hidden
    -fvisibility-inlines-hidden
)
target_link_options(mbrowser_offline_llm PRIVATE
    -Wl,-z,max-page-size=16384
    -Wl,--gc-sections
    -Wl,--version-script=${CMAKE_CURRENT_SOURCE_DIR}/offline_llm.map
)
target_compile_features(mbrowser_offline_llm PRIVATE cxx_std_17)
