cmake_minimum_required(VERSION 3.22)
project(recto_archives C)

set(CMAKE_C_STANDARD 11)
set(CMAKE_C_STANDARD_REQUIRED ON)

set(LA_DIR ${CMAKE_CURRENT_SOURCE_DIR}/third_party/libarchive)
set(LZ_DIR ${CMAKE_CURRENT_SOURCE_DIR}/third_party/lzmasdk)

add_library(rar_static STATIC
    ${LA_DIR}/archive_acl.c
    ${LA_DIR}/archive_blake2s_ref.c
    ${LA_DIR}/archive_blake2sp_ref.c
    ${LA_DIR}/archive_check_magic.c
    ${LA_DIR}/archive_entry.c
    ${LA_DIR}/archive_entry_sparse.c
    ${LA_DIR}/archive_entry_xattr.c
    ${LA_DIR}/archive_options.c
    ${LA_DIR}/archive_ppmd7.c
    ${LA_DIR}/archive_read.c
    ${LA_DIR}/archive_read_support_filter_none.c
    ${LA_DIR}/archive_read_support_format_rar.c
    ${LA_DIR}/archive_read_support_format_rar5.c
    ${LA_DIR}/archive_string.c
    ${LA_DIR}/archive_string_sprintf.c
    ${LA_DIR}/archive_time.c
    ${LA_DIR}/archive_util.c
    ${LA_DIR}/archive_virtual.c
)

target_include_directories(rar_static
    PUBLIC ${LA_DIR}
    PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}
)

target_compile_definitions(rar_static PRIVATE
    __LIBARCHIVE_BUILD
    LIBARCHIVE_STATIC
    "PLATFORM_CONFIG_H=\"la_config.h\""
)

add_library(sevenz_static STATIC
    ${LZ_DIR}/7zArcIn.c
    ${LZ_DIR}/7zBuf.c
    ${LZ_DIR}/7zCrc.c
    ${LZ_DIR}/7zCrcOpt.c
    ${LZ_DIR}/7zDec.c
    ${LZ_DIR}/7zStream.c
    ${LZ_DIR}/Bcj2.c
    ${LZ_DIR}/Bra.c
    ${LZ_DIR}/Bra86.c
    ${LZ_DIR}/CpuArch.c
    ${LZ_DIR}/Delta.c
    ${LZ_DIR}/Lzma2Dec.c
    ${LZ_DIR}/LzmaDec.c
)

target_include_directories(sevenz_static PUBLIC ${LZ_DIR})
target_compile_definitions(sevenz_static PRIVATE NDEBUG)

foreach(target rar_static sevenz_static)
    set_target_properties(${target} PROPERTIES POSITION_INDEPENDENT_CODE ON)
    target_compile_options(${target} PRIVATE
        -O2
        -fvisibility=hidden
        -ffunction-sections
        -fdata-sections
    )
endforeach()

add_library(recto_archives SHARED recto_archives.c)
target_include_directories(recto_archives PRIVATE
    ${LA_DIR}
    ${LZ_DIR}
)
target_compile_options(recto_archives PRIVATE -O2 -fvisibility=hidden)
target_compile_definitions(recto_archives PRIVATE __LIBARCHIVE_BUILD LIBARCHIVE_STATIC)
if(NOT ANDROID)
    if(JNI_INCLUDE_DIR)
        target_include_directories(recto_archives PRIVATE
            "${JNI_INCLUDE_DIR}"
            "${JNI_INCLUDE_DIR}/linux"
        )
    else()
        find_package(JNI REQUIRED)
        target_include_directories(recto_archives PRIVATE ${JNI_INCLUDE_DIRS})
    endif()
endif()

target_link_libraries(recto_archives PRIVATE rar_static sevenz_static z)
target_link_options(recto_archives PRIVATE
    "LINKER:--gc-sections"
    "LINKER:--exclude-libs,ALL"
)

if(ANDROID)
    target_link_options(recto_archives PRIVATE
        "LINKER:-z,max-page-size=16384"
        "LINKER:-z,common-page-size=16384"
    )
endif()
