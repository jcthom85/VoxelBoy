cmake_minimum_required(VERSION 3.22.1)

project(voxelboy LANGUAGES C CXX)

set(SAMEBOY_DIR ${CMAKE_CURRENT_SOURCE_DIR}/third_party/sameboy)
set(SAMEBOY_CORE ${SAMEBOY_DIR}/Core)

if(NOT EXISTS ${SAMEBOY_CORE}/gb.c)
    message(FATAL_ERROR
            "SameBoy sources are missing. Run:\n"
            "  git submodule update --init --recursive")
endif()

# Only Core/ is compiled. The repository's Expat grant excludes HexFiend/, and
# files under iOS/ carry an extra digital-marketplace restriction; neither is
# used here.
file(GLOB SAMEBOY_CORE_SOURCES CONFIGURE_DEPENDS ${SAMEBOY_CORE}/*.c)

# Mirrors the CORE_FILTER rules in SameBoy's Makefile. Rewind and timekeeping
# stay enabled: rewind is a planned product feature, and timekeeping drives
# cartridge RTC (Pokemon Gold/Silver/Crystal and friends).
list(REMOVE_ITEM SAMEBOY_CORE_SOURCES
        ${SAMEBOY_CORE}/debugger.c
        ${SAMEBOY_CORE}/sm83_disassembler.c
        ${SAMEBOY_CORE}/symbol_hash.c
        ${SAMEBOY_CORE}/cheats.c
        ${SAMEBOY_CORE}/cheat_search.c)

add_library(sameboy STATIC ${SAMEBOY_CORE_SOURCES})

# These must be PUBLIC: they change struct layout in gb.h, so native_emulator.cpp
# has to see exactly the same configuration as the core or GB_gameboy_t will
# disagree across the two translation units.
target_compile_definitions(sameboy PUBLIC
        GB_DISABLE_DEBUGGER
        GB_DISABLE_CHEATS
        GB_DISABLE_CHEAT_SEARCH
        GB_VERSION="1.0.3"
        GB_COPYRIGHT_YEAR="2026")

# GB_INTERNAL is for the core's own translation units only.
target_compile_definitions(sameboy PRIVATE GB_INTERNAL _GNU_SOURCE)

target_include_directories(sameboy PUBLIC ${SAMEBOY_CORE})

set_target_properties(sameboy PROPERTIES
        C_STANDARD 11
        C_EXTENSIONS ON
        POSITION_INDEPENDENT_CODE ON)

target_compile_options(sameboy PRIVATE
        -O3
        -fno-strict-aliasing
        -Wno-multichar
        -Wno-unused-result)

add_library(voxelboy SHARED native_emulator.cpp)

target_compile_options(voxelboy PRIVATE -O3)

find_library(log-lib log)
target_link_libraries(voxelboy PRIVATE sameboy ${log-lib})
