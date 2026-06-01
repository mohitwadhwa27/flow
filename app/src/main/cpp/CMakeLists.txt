cmake_minimum_required(VERSION 3.22.1)
project(wispr_native LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

# Force optimization for whisper/llama even when the app builds in Debug.
# Without this, ggml runs ~60x slower than realtime on-device because AGP's
# default Debug uses -O0. This trades native debuggability for usable speed.
set(CMAKE_C_FLAGS_DEBUG   "-O3 -DNDEBUG"   CACHE STRING "" FORCE)
set(CMAKE_CXX_FLAGS_DEBUG "-O3 -DNDEBUG"   CACHE STRING "" FORCE)

# ============================================================================
# Per-backend stub flags. Default: whisper REAL, gemma REAL.
# Using plain set() (not option/cache) so changes take effect on next configure
# without needing to wipe the CMake cache.
# ============================================================================
set(WISPR_WHISPER_STUB OFF)
set(WISPR_GEMMA_STUB   OFF)

add_library(wispr_native SHARED
    whisper_jni.cpp
    gemma_jni.cpp
)

find_library(log-lib log)
target_link_libraries(wispr_native ${log-lib})

# ---- llama.cpp (gemma) ----
# Added FIRST so its (newer) ggml gets built. whisper.cpp guards its own ggml
# add_subdirectory with `if(NOT TARGET ggml)` and will pick this one up.
if(NOT WISPR_GEMMA_STUB)
    if(NOT EXISTS "${CMAKE_CURRENT_SOURCE_DIR}/llama.cpp/CMakeLists.txt")
        message(FATAL_ERROR
            "llama.cpp not found at ${CMAKE_CURRENT_SOURCE_DIR}/llama.cpp. "
            "Run: cd app/src/main/cpp && git clone --depth 1 --branch b4404 https://github.com/ggerganov/llama.cpp"
        )
    endif()
    set(LLAMA_BUILD_TESTS    OFF CACHE BOOL "" FORCE)
    set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
    set(LLAMA_BUILD_SERVER   OFF CACHE BOOL "" FORCE)
    set(LLAMA_CURL           OFF CACHE BOOL "" FORCE)
    set(GGML_OPENMP          OFF CACHE BOOL "" FORCE)
    set(GGML_LLAMAFILE       OFF CACHE BOOL "" FORCE)
    add_subdirectory(llama.cpp ${CMAKE_BINARY_DIR}/llama.cpp EXCLUDE_FROM_ALL)
    target_link_libraries(wispr_native llama)
    target_include_directories(wispr_native PRIVATE
        llama.cpp/include
        llama.cpp/ggml/include
    )
    target_compile_definitions(wispr_native PRIVATE WISPR_REAL_GEMMA=1)
endif()

# ---- whisper.cpp ----
if(NOT WISPR_WHISPER_STUB)
    if(NOT EXISTS "${CMAKE_CURRENT_SOURCE_DIR}/whisper.cpp/CMakeLists.txt")
        message(FATAL_ERROR
            "whisper.cpp not found at ${CMAKE_CURRENT_SOURCE_DIR}/whisper.cpp. "
            "Run: cd app/src/main/cpp && git clone --depth 1 --branch v1.7.5 https://github.com/ggerganov/whisper.cpp"
        )
    endif()
    set(WHISPER_BUILD_TESTS    OFF CACHE BOOL "" FORCE)
    set(WHISPER_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
    set(WHISPER_BUILD_SERVER   OFF CACHE BOOL "" FORCE)
    add_subdirectory(whisper.cpp ${CMAKE_BINARY_DIR}/whisper.cpp EXCLUDE_FROM_ALL)
    target_link_libraries(wispr_native whisper)
    target_include_directories(wispr_native PRIVATE whisper.cpp/include)
    target_compile_definitions(wispr_native PRIVATE WISPR_REAL_WHISPER=1)
endif()
