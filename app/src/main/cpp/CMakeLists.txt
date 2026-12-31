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
target_link_options(lexora_core PRIVATE "-Wl,-z,max-page-size=16384")
target_link_libraries(lexora_core zstd sqlite3 log dl)

