cmake_minimum_required(VERSION 3.22.1)
project(livia)

# Configuração do llama.cpp (o motor que roda a IA)
set(BUILD_SHARED_LIBS ON CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(LLAMA_CURL OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
# Gera várias versões do motor (para processadores antigos e novos) e escolhe a certa no celular
set(GGML_BACKEND_DL ON CACHE BOOL "" FORCE)
set(GGML_CPU_ALL_VARIANTS ON CACHE BOOL "" FORCE)

# Pasta onde o Android Studio/Gradle espera as bibliotecas (o llama.cpp troca isso internamente)
set(LIVIA_LIB_DIR ${CMAKE_LIBRARY_OUTPUT_DIRECTORY})

add_subdirectory(llama.cpp)

foreach(t llama ggml ggml-base
          ggml-cpu-android_armv8.0_1 ggml-cpu-android_armv8.2_1
          ggml-cpu-android_armv8.2_2 ggml-cpu-android_armv8.6_1)
    if (TARGET ${t})
        set_target_properties(${t} PROPERTIES LIBRARY_OUTPUT_DIRECTORY ${LIVIA_LIB_DIR})
    endif()
endforeach()

add_library(livia SHARED livia.cpp)
target_link_libraries(livia llama log android)
