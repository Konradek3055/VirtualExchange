# VirtualExchange Engine (VX). Biblioteka wspólna dla Androida (JNI), PC i testów.
cmake_minimum_required(VERSION 3.18)
project(vxengine CXX)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

file(GLOB VX_SOURCES ${CMAKE_CURRENT_LIST_DIR}/src/vx/*.cpp)
file(GLOB ENGINE_SOURCES ${CMAKE_CURRENT_LIST_DIR}/src/engine/*.cpp)
set(RENDER_SOURCES ${CMAKE_CURRENT_LIST_DIR}/src/render/renderer.cpp)

if(ANDROID)
    add_library(vxengine SHARED ${VX_SOURCES} ${ENGINE_SOURCES} ${RENDER_SOURCES} ${CMAKE_CURRENT_LIST_DIR}/platform/android/vxe_jni.cpp)
    target_compile_options(vxengine PRIVATE -O2 -fexceptions -frtti)
    target_link_libraries(vxengine GLESv3 log android)
else()
    # Testy języka (bez grafiki)
    add_executable(vx_tests ${VX_SOURCES} ${CMAKE_CURRENT_LIST_DIR}/tests/vx_tests.cpp)
endif()
