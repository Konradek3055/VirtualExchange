# VirtualExchange Engine (VX). Biblioteka wspólna dla Androida (JNI), PC i testów.
cmake_minimum_required(VERSION 3.18)
project(vxengine CXX)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

file(GLOB VX_SOURCES ${CMAKE_CURRENT_LIST_DIR}/src/vx/*.cpp)
file(GLOB ENGINE_SOURCES ${CMAKE_CURRENT_LIST_DIR}/src/engine/*.cpp)
set(RENDER_SOURCES ${CMAKE_CURRENT_LIST_DIR}/src/render/renderer.cpp)

if(ANDROID)
    add_library(vxengine SHARED ${VX_SOURCES} ${ENGINE_SOURCES} ${RENDER_SOURCES} ${CMAKE_CURRENT_LIST_DIR}/src/core/json.cpp
                ${CMAKE_CURRENT_LIST_DIR}/src/app/project.cpp ${CMAKE_CURRENT_LIST_DIR}/platform/android/vxe_jni.cpp)
    target_compile_options(vxengine PRIVATE -O2 -fexceptions -frtti)
    target_link_libraries(vxengine GLESv3 log android)
else()
    # Testy języka (bez grafiki)
    add_executable(vx_tests ${VX_SOURCES} ${CMAKE_CURRENT_LIST_DIR}/tests/vx_tests.cpp)
    option(VXE_DESKTOP "Aplikacja na PC: edytor + gra + testy + API (GLFW, OpenGL 3.3, Dear ImGui)" OFF)
    if(VXE_DESKTOP)
        include(FetchContent)
        set(GLFW_BUILD_DOCS OFF CACHE BOOL "" FORCE)
        set(GLFW_BUILD_TESTS OFF CACHE BOOL "" FORCE)
        set(GLFW_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
        set(GLFW_BUILD_WAYLAND OFF CACHE BOOL "" FORCE)
        FetchContent_Declare(glfw GIT_REPOSITORY https://github.com/glfw/glfw.git GIT_TAG 3.4 GIT_SHALLOW TRUE)
        FetchContent_Declare(imgui GIT_REPOSITORY https://github.com/ocornut/imgui.git GIT_TAG v1.91.6-docking GIT_SHALLOW TRUE)
        FetchContent_MakeAvailable(glfw imgui)
        add_library(imgui STATIC ${imgui_SOURCE_DIR}/imgui.cpp ${imgui_SOURCE_DIR}/imgui_draw.cpp ${imgui_SOURCE_DIR}/imgui_tables.cpp
            ${imgui_SOURCE_DIR}/imgui_widgets.cpp ${imgui_SOURCE_DIR}/imgui_demo.cpp ${imgui_SOURCE_DIR}/misc/cpp/imgui_stdlib.cpp
            ${imgui_SOURCE_DIR}/backends/imgui_impl_glfw.cpp ${imgui_SOURCE_DIR}/backends/imgui_impl_opengl3.cpp)
        target_include_directories(imgui PUBLIC ${imgui_SOURCE_DIR} ${imgui_SOURCE_DIR}/backends)
        target_link_libraries(imgui PUBLIC glfw)
        add_executable(vxengine ${VX_SOURCES} ${ENGINE_SOURCES} ${RENDER_SOURCES} ${CMAKE_CURRENT_LIST_DIR}/src/render/glload.cpp
                       ${CMAKE_CURRENT_LIST_DIR}/src/core/json.cpp ${CMAKE_CURRENT_LIST_DIR}/src/app/project.cpp
                       ${CMAKE_CURRENT_LIST_DIR}/platform/desktop/main.cpp ${CMAKE_CURRENT_LIST_DIR}/platform/desktop/editor.cpp)
        target_link_libraries(vxengine imgui glfw)
        if(MSVC)
            target_compile_options(vxengine PRIVATE /utf-8 /O2 /EHsc)
            target_compile_options(imgui PRIVATE /utf-8)
            target_compile_definitions(vxengine PRIVATE _USE_MATH_DEFINES _CRT_SECURE_NO_WARNINGS)
        endif()
        add_custom_command(TARGET vxengine POST_BUILD COMMAND ${CMAKE_COMMAND} -E copy_directory
                           ${CMAKE_CURRENT_LIST_DIR}/assets/vx $<TARGET_FILE_DIR:vxengine>/examples)
    endif()
endif()
