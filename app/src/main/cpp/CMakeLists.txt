cmake_minimum_required(VERSION 3.22.1)
project("lexora_core" LANGUAGES C CXX)

find_package(oboe REQUIRED CONFIG)

# --- Lexora: Zstandard 1.5.7 ---
set(ZSTD_DIR ${CMAKE_CURRENT_SOURCE_DIR}/third_party/zstd)
file(GLOB ZSTD_SOURCES
    ${ZSTD_DIR}/common/*.c
    ${ZSTD_DIR}/compress/*.c
    ${ZSTD_DIR}/decompress/*.c
)
add_library(zstd STATIC ${ZSTD_SOURCES})
target_include_directories(zstd PUBLIC ${ZSTD_DIR})
target_compile_options(zstd PRIVATE -O3 -w)

# --- Lexora: SQLite 3.46 + sqlite-vec 0.1.9 ---
set(SQLITE_DIR ${CMAKE_CURRENT_SOURCE_DIR}/third_party/sqlite)
set(SQLITE_VEC_DIR ${CMAKE_CURRENT_SOURCE_DIR}/third_party/sqlite_vec)

add_library(sqlite3 STATIC ${SQLITE_DIR}/sqlite3.c ${SQLITE_VEC_DIR}/sqlite-vec.c)
target_include_directories(sqlite3 PUBLIC ${SQLITE_DIR} ${SQLITE_VEC_DIR})
target_compile_definitions(sqlite3 PRIVATE
    SQLITE_ENABLE_FTS5
    SQLITE_CORE
    SQLITE_VEC_STATIC
    SQLITE_THREADSAFE=1
    SQLITE_DEFAULT_MEMSTATUS=0
    SQLITE_OMIT_LOAD_EXTENSION
)
target_compile_options(sqlite3 PRIVATE -O3 -w)

set(ORT_INCLUDE ${CMAKE_CURRENT_SOURCE_DIR}/third_party/onnxruntime)

# --- Lexora: Oboe DSP ---
add_library(lexora_oboe SHARED
    lexora_oboe_engine.cpp
    lexora_wake_dsp.cpp
)
set_target_properties(lexora_oboe PROPERTIES
    CXX_STANDARD 20
    CXX_STANDARD_REQUIRED ON
)
target_compile_options(lexora_oboe PRIVATE
    -O3
    -fno-math-errno
    -fvisibility=hidden
    -Wall
)
target_link_options(lexora_oboe PRIVATE "-Wl,-z,max-page-size=16384")
target_link_libraries(lexora_oboe
    oboe::oboe
    log
    android
)

# --- Lexora: core (sqlite-vec bridge + native embeddings) ---
add_library(lexora_core SHARED lexora_core.cpp onnx_embed.cpp sqlite_vec_bridge.cpp)
target_compile_features(lexora_core PRIVATE cxx_std_20)
target_include_directories(lexora_core PRIVATE ${ORT_INCLUDE} ${SQLITE_DIR} ${SQLITE_VEC_DIR})
target_compile_options(lexora_core PRIVATE -O3 -fno-math-errno -Wall -Wextra -Wno-unused-parameter)
target_link_libraries(lexora_core zstd sqlite3 log dl)

# --- Lexora Phase 4: ZONOS3-Mini native C++/ggml JNI engine (arm64-v8a only) ---
if (CMAKE_ANDROID_ARCH_ABI STREQUAL "arm64-v8a" OR ANDROID_ABI STREQUAL "arm64-v8a")
    set(ZONOS_VENDOR_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/../../../.zonos-vendor" CACHE PATH "Fetched upstream ZONOS3-Mini/ggml root")
    set(ZONOS3_SRC_DIR "${ZONOS_VENDOR_ROOT}/zonos3-mini" CACHE PATH "Pinned Zyphra/ZONOS3-Mini checkout")
    set(GGML_SRC_DIR "${ZONOS_VENDOR_ROOT}/ggml" CACHE PATH "Pinned ggml-org/ggml checkout")
    set(ZONOS3_GGML_DIR "${ZONOS3_SRC_DIR}/servers/ggml")

    if (NOT EXISTS "${GGML_SRC_DIR}/CMakeLists.txt")
        message(FATAL_ERROR "Missing pinned ggml sources at ${GGML_SRC_DIR}. Run ':app:prepareZonosSources' first.")
    endif()
    if (NOT EXISTS "${ZONOS3_GGML_DIR}/src/zonos3.cpp")
        message(FATAL_ERROR "Missing pinned ZONOS3-Mini sources at ${ZONOS3_GGML_DIR}. Run ':app:prepareZonosSources' first.")
    endif()

    # Apply upstream patch declaring ggml_conv_1d_implicit (referenced by zac.cpp even on CPU builds).
    # Note: app/.zonos-vendor/ is gitignored in the parent Lexora repo and has no .git directory
    # of its own. Without GIT_CEILING_DIRECTORIES, `git apply` climbs to the parent repo, skips
    # every file matching .gitignore, and silently exits 0.
    file(REAL_PATH "${ZONOS_VENDOR_ROOT}" ZONOS_VENDOR_ROOT_ABS)
    file(REAL_PATH "${GGML_SRC_DIR}" GGML_SRC_DIR_ABS)
    file(REAL_PATH "${ZONOS3_GGML_DIR}" ZONOS3_GGML_DIR_ABS)
    set(ZONOS_REQUIRED_PATCH "${ZONOS3_GGML_DIR_ABS}/patches/metal-conv1d-implicit.patch")
    if (NOT EXISTS "${ZONOS_REQUIRED_PATCH}")
        message(FATAL_ERROR "Missing required ggml patch: ${ZONOS_REQUIRED_PATCH}. Run ':app:prepareZonosSources' first.")
    endif()

    find_package(Git REQUIRED)
    set(_zonos_git_env "${CMAKE_COMMAND}" -E env "GIT_CEILING_DIRECTORIES=${ZONOS_VENDOR_ROOT_ABS}" "${GIT_EXECUTABLE}")

    # Check both header presence and reverse-apply check so a stale/partial tree is caught cleanly.
    file(READ "${GGML_SRC_DIR_ABS}/include/ggml.h" _zonos_ggml_header_pre)
    string(FIND "${_zonos_ggml_header_pre}" "ggml_conv_1d_implicit" _zonos_conv1d_pre_pos)

    execute_process(
        COMMAND ${_zonos_git_env} apply --reverse --check "${ZONOS_REQUIRED_PATCH}"
        WORKING_DIRECTORY "${GGML_SRC_DIR_ABS}"
        RESULT_VARIABLE _zonos_patch_applied
        OUTPUT_VARIABLE _zonos_rev_out
        ERROR_VARIABLE _zonos_rev_err
    )
    if (_zonos_patch_applied EQUAL 0 AND NOT _zonos_conv1d_pre_pos EQUAL -1)
        message(STATUS "ggml patch already applied: metal-conv1d-implicit.patch")
    else()
        execute_process(
            COMMAND ${_zonos_git_env} apply "${ZONOS_REQUIRED_PATCH}"
            WORKING_DIRECTORY "${GGML_SRC_DIR_ABS}"
            RESULT_VARIABLE _zonos_patch_rc
            OUTPUT_VARIABLE _zonos_patch_out
            ERROR_VARIABLE _zonos_patch_err
        )
        if (_zonos_patch_rc EQUAL 0)
            message(STATUS "ggml patch applied: metal-conv1d-implicit.patch")
        else()
            message(FATAL_ERROR
                "Failed to apply ${ZONOS_REQUIRED_PATCH} in ${GGML_SRC_DIR_ABS} (rc=${_zonos_patch_rc}):\n"
                "${_zonos_patch_out}\n${_zonos_patch_err}\n"
                "Reverse-check (rc=${_zonos_patch_applied}):\n${_zonos_rev_out}\n${_zonos_rev_err}")
        endif()
    endif()

    # Explicitly verify required symbols exist so configure fails loudly if patching ever regresses.
    file(READ "${GGML_SRC_DIR_ABS}/include/ggml.h" _zonos_ggml_header_post)
    string(FIND "${_zonos_ggml_header_post}" "ggml_conv_1d_implicit" _zonos_conv1d_h_pos)
    string(FIND "${_zonos_ggml_header_post}" "GGML_OP_CONV_1D_IMPLICIT" _zonos_conv1d_op_pos)
    if (_zonos_conv1d_h_pos EQUAL -1 OR _zonos_conv1d_op_pos EQUAL -1)
        message(FATAL_ERROR "ggml patch verification failed: missing ggml_conv_1d_implicit / GGML_OP_CONV_1D_IMPLICIT in ${GGML_SRC_DIR_ABS}/include/ggml.h")
    endif()
    file(READ "${GGML_SRC_DIR_ABS}/src/ggml.c" _zonos_ggml_c_post)
    string(FIND "${_zonos_ggml_c_post}" "ggml_conv_1d_implicit" _zonos_conv1d_c_pos)
    if (_zonos_conv1d_c_pos EQUAL -1)
        message(FATAL_ERROR "ggml patch verification failed: missing ggml_conv_1d_implicit in ${GGML_SRC_DIR_ABS}/src/ggml.c")
    endif()
    file(READ "${GGML_SRC_DIR_ABS}/src/ggml-cpu/ops.cpp" _zonos_ggml_ops_post)
    string(FIND "${_zonos_ggml_ops_post}" "ggml_compute_forward_conv_1d_implicit" _zonos_conv1d_ops_pos)
    if (_zonos_conv1d_ops_pos EQUAL -1)
        message(FATAL_ERROR "ggml patch verification failed: missing ggml_compute_forward_conv_1d_implicit in ${GGML_SRC_DIR_ABS}/src/ggml-cpu/ops.cpp")
    endif()

    # Static ggml CPU backend with NEON + dotprod + FP16 + Q4_0 runtime repack (no OpenMP .so dependency).
    # Override -DGGML_CPU_ARM_ARCH=armv8-a if targeting pre-2019 ARMv8.0-only hardware.
    set(CMAKE_POSITION_INDEPENDENT_CODE ON)
    set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
    set(GGML_STATIC OFF CACHE BOOL "" FORCE)
    set(GGML_BUILD_TESTS OFF CACHE BOOL "" FORCE)
    set(GGML_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
    set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
    set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
    set(GGML_BLAS OFF CACHE BOOL "" FORCE)
    set(GGML_ACCELERATE OFF CACHE BOOL "" FORCE)
    set(GGML_METAL OFF CACHE BOOL "" FORCE)
    set(GGML_CUDA OFF CACHE BOOL "" FORCE)
    set(GGML_VULKAN OFF CACHE BOOL "" FORCE)
    set(GGML_SYCL OFF CACHE BOOL "" FORCE)
    set(GGML_HIP OFF CACHE BOOL "" FORCE)
    set(GGML_MUSA OFF CACHE BOOL "" FORCE)
    set(GGML_KOMPUTE OFF CACHE BOOL "" FORCE)
    set(GGML_RPC OFF CACHE BOOL "" FORCE)
    set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
    set(GGML_CPU_REPACK ON CACHE BOOL "" FORCE)
    set(GGML_CPU_ARM_ARCH "armv8.2-a+dotprod+fp16" CACHE STRING "ggml ARM64 ISA target")

    add_subdirectory("${GGML_SRC_DIR}" "${CMAKE_CURRENT_BINARY_DIR}/ggml")

    # Embed ZONOS3-Mini JSON registries (matches upstream servers/ggml/CMakeLists.txt).
    function(lexora_zonos_embed_json source symbol header)
        set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS "${source}")
        file(READ "${source}" hex HEX)
        string(LENGTH "${hex}" hex_len)
        math(EXPR ZONOS3_EMBED_LEN "${hex_len} / 2")
        string(REGEX REPLACE "([0-9a-f][0-9a-f])" "0x\\1," ZONOS3_EMBED_BYTES "${hex}")
        file(RELATIVE_PATH ZONOS3_EMBED_SOURCE "${ZONOS3_SRC_DIR}" "${source}")
        set(ZONOS3_EMBED_SYMBOL "${symbol}")
        configure_file(
            "${ZONOS3_GGML_DIR}/src/embed-json.h.in"
            "${CMAKE_CURRENT_BINARY_DIR}/zonos_generated/${header}"
            @ONLY
        )
    endfunction()

    lexora_zonos_embed_json(
        "${ZONOS3_SRC_DIR}/model/src/zonos3/registries/languages.json"
        zonos3_languages_json
        zonos3-languages-json.h
    )
    lexora_zonos_embed_json(
        "${ZONOS3_SRC_DIR}/model/src/zonos3/registries/generation.json"
        zonos3_generation_json
        zonos3-generation-json.h
    )

    add_library(zonos_textnorm_stub STATIC
        zonos_textnorm_stub.cpp
    )
    target_include_directories(zonos_textnorm_stub PUBLIC "${CMAKE_CURRENT_SOURCE_DIR}")
    target_compile_features(zonos_textnorm_stub PRIVATE cxx_std_20)
    target_compile_options(zonos_textnorm_stub PRIVATE -O3 -fvisibility=hidden)

    add_library(zonos_jni SHARED
        zonos_jni.cpp
        "${ZONOS3_GGML_DIR}/src/zonos3-text.cpp"
        "${ZONOS3_GGML_DIR}/src/zonos3.cpp"
        "${ZONOS3_GGML_DIR}/src/zonos3-graph.cpp"
        "${ZONOS3_GGML_DIR}/src/zonos3-sampler.cpp"
        "${ZONOS3_GGML_DIR}/src/zonos3-prompt.cpp"
        "${ZONOS3_GGML_DIR}/src/zonos3-tokenizer.cpp"
        "${ZONOS3_GGML_DIR}/src/zonos3-steer.cpp"
        "${ZONOS3_GGML_DIR}/src/zonos3-accent.cpp"
        "${ZONOS3_GGML_DIR}/src/zonos3-languages.cpp"
        "${ZONOS3_GGML_DIR}/src/zonos3-generation.cpp"
        "${ZONOS3_GGML_DIR}/src/zac.cpp"
        "${ZONOS3_GGML_DIR}/src/spk-encoder.cpp"
        "${ZONOS3_GGML_DIR}/src/wav.cpp"
    )
    target_compile_features(zonos_jni PRIVATE cxx_std_20)
    target_include_directories(zonos_jni PRIVATE
        "${CMAKE_CURRENT_SOURCE_DIR}"
        "${ZONOS3_GGML_DIR}/src"
        "${ZONOS3_GGML_DIR}/vendor"
        "${GGML_SRC_DIR}/include"
        "${CMAKE_CURRENT_BINARY_DIR}/zonos_generated"
    )
    target_compile_options(zonos_jni PRIVATE
        -O3
        -fno-math-errno
        -fvisibility=hidden
        -Wno-unused-parameter
        -Wno-missing-field-initializers
    )
    target_link_options(zonos_jni PRIVATE "-Wl,-z,max-page-size=16384")
    target_link_libraries(zonos_jni
        PRIVATE
        ggml
        zonos_textnorm_stub
        android
        log
        dl
        m
    )
endif()

