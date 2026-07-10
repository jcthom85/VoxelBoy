cmake_minimum_required(VERSION 3.22.1)

project(voxelboy LANGUAGES C CXX)

set(GEARBOY_DIR ${CMAKE_CURRENT_SOURCE_DIR}/third_party/gearboy)

file(GLOB GEARBOY_CORE_SOURCES CONFIGURE_DEPENDS
        ${GEARBOY_DIR}/src/*.cpp
        ${GEARBOY_DIR}/src/audio/*.cpp)

add_library(voxelboy SHARED
        native_emulator.cpp
        ${GEARBOY_CORE_SOURCES}
        ${GEARBOY_DIR}/platforms/shared/dependencies/miniz/miniz.c)

target_include_directories(voxelboy PRIVATE
        ${GEARBOY_DIR}/src
        ${GEARBOY_DIR}/src/audio
        ${GEARBOY_DIR}/platforms/shared/dependencies/miniz)

target_compile_definitions(voxelboy PRIVATE
        GEARBOY_DISABLE_DISASSEMBLER
        GEARBOY_DISABLE_VGMRECORDER
        EMULATOR_BUILD="VoxelBoy")

target_compile_options(voxelboy PRIVATE
        $<$<COMPILE_LANGUAGE:CXX>:-O3>
        $<$<COMPILE_LANGUAGE:C>:-O3>)

find_library(log-lib log)
target_link_libraries(voxelboy PRIVATE ${log-lib})
