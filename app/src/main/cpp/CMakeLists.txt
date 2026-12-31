cmake_minimum_required(VERSION 3.22)
project(petllm LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# Nothing in the app says where it was built: llama.cpp keeps the full path of its files for its error messages.
add_compile_options(-ffile-prefix-map=${CMAKE_SOURCE_DIR}=. -ffile-prefix-map=${CMAKE_BINARY_DIR}=.)

# llama.cpp at tag b13605, checked against its SHA-256 before anything is built from it.
include(FetchContent)
FetchContent_Declare(llama
    URL https://github.com/ggml-org/llama.cpp/archive/refs/tags/b13605.tar.gz
    URL_HASH SHA256=579c259dfa4ac62adf340e929be7fb211d78e18b8c5782310043cf0b13bedab4
    DOWNLOAD_EXTRACT_TIMESTAMP TRUE)

# Only the library: no tools, servers, downloads or HTTPS.
set(BUILD_SHARED_LIBS ON CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_APP OFF CACHE BOOL "" FORCE)
set(LLAMA_OPENSSL OFF CACHE BOOL "" FORCE)
# One CPU backend per Android CPU generation, picked at runtime: the partner's phone may not have the same chip.
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_BACKEND_DL ON CACHE BOOL "" FORCE)
set(GGML_CPU_ALL_VARIANTS ON CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
FetchContent_MakeAvailable(llama)

add_library(petllm SHARED pet_llm.cpp)
target_link_libraries(petllm PRIVATE llama ggml)

add_library(sealed SHARED sealed.c)
