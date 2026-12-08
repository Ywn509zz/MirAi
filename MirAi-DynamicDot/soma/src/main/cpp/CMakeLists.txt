cmake_minimum_required(VERSION 3.22.1)
project("soma_llm" LANGUAGES C CXX)
set(CMAKE_CXX_STANDARD 17)

# llama.cpp (third_party/llama.cpp à la racine du dépôt MirAi) : uniquement le processeur, variantes ARM chargées à l'exécution
set(GGML_SYSTEM_ARCH "ARM")
set(GGML_CPU_KLEIDIAI OFF)
set(GGML_OPENMP ON)
set(LLAMA_SRC ${CMAKE_CURRENT_LIST_DIR}/../../../../../third_party/llama.cpp)
add_subdirectory(${LLAMA_SRC} build-llama)

add_library(soma_llm SHARED soma_llm.cpp)
target_include_directories(soma_llm PRIVATE
        ${LLAMA_SRC} ${LLAMA_SRC}/common ${LLAMA_SRC}/include ${LLAMA_SRC}/ggml/include ${LLAMA_SRC}/ggml/src)
target_link_libraries(soma_llm llama llama-common android log)
