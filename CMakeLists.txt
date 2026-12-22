cmake_minimum_required(VERSION 3.24)
project(android_windows_engine C CXX RC)

set(AOSP "${CMAKE_SOURCE_DIR}/aosp" CACHE PATH "AOSP projects from aosp.lock")
if(NOT EXISTS "${AOSP}/art/dexdump/dexdump_main.cc")
  message(FATAL_ERROR "AOSP sources are missing: run tools/fetch_aosp.sh")
endif()
if(NOT CMAKE_BUILD_TYPE)
  set(CMAKE_BUILD_TYPE Release)
endif()

set(CMAKE_CXX_STANDARD 23)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
find_package(Python3 REQUIRED COMPONENTS Interpreter)

# The settings Android's own build uses for its Windows host tools.
add_compile_definitions(
  WIN32_LEAN_AND_MEAN NOMINMAX _WIN32_WINNT=0x0A00 WINVER=0x0A00
  _FILE_OFFSET_BITS=64 __USE_MINGW_ANSI_STDIO=1)
# Empty, like the #define in the AOSP files that set it themselves.
add_compile_options(-D_POSIX_THREAD_SAFE_FUNCTIONS=)
add_compile_options(-g -fno-strict-aliasing "$<$<COMPILE_LANGUAGE:CXX>:-fno-exceptions>"
  "-ffile-prefix-map=${CMAKE_SOURCE_DIR}=.")

# zlib
set(Z "${AOSP}/external/zlib")
add_library(z STATIC
  ${Z}/adler32.c ${Z}/adler32_simd.c ${Z}/compress.c ${Z}/cpu_features.c
  ${Z}/crc32.c ${Z}/crc32_simd.c ${Z}/crc_folding.c ${Z}/deflate.c
  ${Z}/gzclose.c ${Z}/gzlib.c ${Z}/gzread.c ${Z}/gzwrite.c ${Z}/infback.c
  ${Z}/inffast.c ${Z}/inftrees.c ${Z}/trees.c ${Z}/uncompr.c ${Z}/zutil.c
  ${Z}/contrib/optimizations/inffast_chunk.c ${Z}/contrib/optimizations/inflate.c)
target_include_directories(z PUBLIC ${Z})
target_compile_definitions(z PRIVATE HAVE_HIDDEN CHROMIUM_ZLIB_NO_CASTAGNOLI
  ADLER32_SIMD_SSSE3 DEFLATE_SLIDE_HASH_SSE2 INFLATE_CHUNK_SIMD_SSE2
  CRC32_SIMD_SSE42_PCLMUL DEFLATE_CHUNK_WRITE_64LE INFLATE_CHUNK_READ_64LE
  X86_WINDOWS PUBLIC ZLIB_CONST)
target_compile_options(z PRIVATE -Wno-deprecated-non-prototype)

# fmtlib, tinyxml2
add_library(fmt STATIC ${AOSP}/external/fmtlib/src/format.cc)
target_include_directories(fmt PUBLIC ${AOSP}/external/fmtlib/include)
add_library(tinyxml2 STATIC ${AOSP}/external/tinyxml2/tinyxml2.cpp)
target_include_directories(tinyxml2 PUBLIC ${AOSP}/external/tinyxml2)

# liblog and libbase use each other's headers
set(LOG "${AOSP}/system/logging/liblog")
set(BASE "${AOSP}/system/libbase")
add_library(platform_headers INTERFACE)
target_include_directories(platform_headers INTERFACE
  ${LOG}/include ${BASE}/include ${AOSP}/system/core/libcutils/include
  ${AOSP}/external/fmtlib/include)

add_library(log STATIC ${LOG}/log_event_list.cpp ${LOG}/log_event_write.cpp
  ${LOG}/logger_name.cpp ${LOG}/logger_read.cpp ${LOG}/logger_write.cpp
  ${LOG}/logprint.cpp ${LOG}/properties.cpp)
target_link_libraries(log PUBLIC platform_headers)
target_compile_definitions(log PRIVATE LIBLOG_LOG_TAG=1006
  SNET_EVENT_LOG_TAG=1397638484 ANDROID_DEBUGGABLE=0)

add_library(base STATIC
  ${BASE}/chrono_utils.cpp ${BASE}/file.cpp ${BASE}/hex.cpp ${BASE}/logging.cpp
  ${BASE}/mapped_file.cpp ${BASE}/parsebool.cpp ${BASE}/parsenetaddress.cpp
  ${BASE}/posix_strerror_r.cpp ${BASE}/process.cpp ${BASE}/properties.cpp
  ${BASE}/result.cpp ${BASE}/stringprintf.cpp ${BASE}/strings.cpp
  ${BASE}/threads.cpp ${BASE}/test_utils.cpp ${BASE}/errors_windows.cpp
  ${BASE}/utf8.cpp)
target_link_libraries(base PUBLIC platform_headers log fmt ws2_32)

# libziparchive
set(ZIP "${AOSP}/system/libziparchive")
add_library(ziparchive STATIC ${ZIP}/zip_archive.cc
  ${ZIP}/zip_archive_stream_entry.cc ${ZIP}/zip_cd_entry_map.cc
  ${ZIP}/zip_error.cpp ${ZIP}/zip_writer.cc)
target_include_directories(ziparchive PUBLIC ${ZIP}/include
  ${AOSP}/external/googletest/googletest/include PRIVATE ${ZIP}/incfs_support/include)
target_compile_options(ziparchive PRIVATE -mno-ms-bitfields)
target_link_libraries(ziparchive PUBLIC base z)

# ART
set(ART "${AOSP}/art")
function(art_operator_out target base)
  foreach(header ${ARGN})
    string(REPLACE "/" "_" name "${header}")
    set(out "${CMAKE_BINARY_DIR}/gen/${target}_${name}.operator_out.cc")
    # The generator needs the path to start with art/, as in an Android tree.
    add_custom_command(OUTPUT "${out}"
      COMMAND "${CMAKE_COMMAND}" -E make_directory "${CMAKE_BINARY_DIR}/gen"
      COMMAND "${Python3_EXECUTABLE}" art/tools/generate_operator_out.py
              "art/${base}" "art/${base}/${header}" > "${out}"
      WORKING_DIRECTORY "${AOSP}"
      DEPENDS "${ART}/${base}/${header}" "${ART}/tools/generate_operator_out.py"
      VERBATIM)
    target_sources(${target} PRIVATE "${out}")
  endforeach()
endfunction()

add_library(art_config INTERFACE)
target_compile_definitions(art_config INTERFACE
  ART_PAGE_SIZE_AGNOSTIC=1 ART_FRAME_SIZE_LIMIT=1736 ART_DEFAULT_GC_TYPE_IS_CMC
  ART_BASE_ADDRESS=0x70000000 ART_BASE_ADDRESS_MIN_DELTA=-0x1000000
  ART_BASE_ADDRESS_MAX_DELTA=0x1000000 ART_STACK_OVERFLOW_GAP_arm=8192
  ART_STACK_OVERFLOW_GAP_arm64=8192 ART_STACK_OVERFLOW_GAP_riscv64=8192
  ART_STACK_OVERFLOW_GAP_x86=8192 ART_STACK_OVERFLOW_GAP_x86_64=8192)
target_compile_options(art_config INTERFACE
  "$<$<COMPILE_LANGUAGE:CXX>:-fno-rtti>" -msse4.2 -mpopcnt -Wno-invalid-offsetof)

add_library(artpalette STATIC ${ART}/libartpalette/system/palette_fake.cc)
# palette_fake.cc uses std::atomic_ref without including <atomic>.
target_compile_options(artpalette PRIVATE "SHELL:-include atomic")
target_include_directories(artpalette PUBLIC ${ART}/libartpalette/include
  ${AOSP}/libnativehelper/include_jni)
target_link_libraries(artpalette PUBLIC base art_config)

set(AB "${ART}/libartbase")
set(artbase_sources arch/instruction_set base/allocator base/arena_allocator
  base/arena_bit_vector base/bit_vector base/compiler_filter base/file_magic
  base/file_utils base/flags base/hex_dump base/logging base/calloc_arena_pool
  base/membarrier base/memfd base/memory_region base/mem_map
  base/metrics/metrics_common base/os_linux base/pointer_size base/runtime_debug
  base/scoped_arena_allocator base/scoped_flock base/socket_peer_is_trusted
  base/time_utils base/unix_file/fd_file base/unix_file/random_access_file_utils
  base/utils base/zip_archive)
list(TRANSFORM artbase_sources PREPEND "${AB}/")
list(TRANSFORM artbase_sources APPEND ".cc")
add_library(artbase STATIC ${artbase_sources} compat/mem_map_windows.cc)
target_include_directories(artbase PUBLIC ${AB})
target_link_libraries(artbase PUBLIC artpalette ziparchive tinyxml2)
art_operator_out(artbase libartbase arch/instruction_set.h base/allocator.h
  base/unix_file/fd_file.h)

set(DF "${ART}/libdexfile")
set(dexfile_sources art_dex_file_loader descriptors_names dex_file
  dex_file_exception_helpers dex_file_loader dex_file_tracking_registrar
  dex_file_verifier dex_instruction modifiers primitive signature
  standard_dex_file type_lookup_table utf)
list(TRANSFORM dexfile_sources PREPEND "${DF}/dex/")
list(TRANSFORM dexfile_sources APPEND ".cc")
add_library(dexfile STATIC ${dexfile_sources})
target_include_directories(dexfile PUBLIC ${DF} ${DF}/external/include)
target_compile_definitions(dexfile PRIVATE STATIC_LIB)
target_link_libraries(dexfile PUBLIC artbase)
art_operator_out(dexfile libdexfile dex/dex_file.h dex/dex_instruction.h
  dex/dex_instruction_utils.h dex/invoke_type.h)

add_executable(dexdump ${ART}/dexdump/dexdump_cfg.cc
  ${ART}/dexdump/dexdump_main.cc ${ART}/dexdump/dexdump.cc
  compat/utf8.rc)
# clock_gettime is in winpthread, which the static C++ runtime also uses.
target_link_libraries(dexdump PRIVATE dexfile winpthread)
target_link_options(dexdump PRIVATE -static)

add_executable(mem_map_test tests/mem_map_test.cc compat/utf8.rc)
target_link_libraries(mem_map_test PRIVATE artbase winpthread)
target_link_options(mem_map_test PRIVATE -static)
