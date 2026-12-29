# android-run: runs Android's own x86-64 programs on Windows.
cmake_minimum_required(VERSION 3.24)
project(android_run C CXX ASM RC)
if(NOT CMAKE_BUILD_TYPE)
  set(CMAKE_BUILD_TYPE Release)
endif()
set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

add_executable(android-run binder.cc box.cc camera.cc enter.S family.cc file.cc futex.cc lock.cc log.cc made.cc main.cc memory.cc net.cc panel.cc patch.cc phone.cc place.cc print.cc process.cc roots.cc
               seal.cc shared.cc shell.cc gl.cc signal.cc sound.cc speech.cc syscall.cc system.cc thread.cc timer.cc tty.cc wake.cc who.cc window.cc wire.cc x86.cc ../compat/utf8.rc)
target_compile_definitions(android-run PRIVATE UNICODE _UNICODE _WIN32_WINNT=0x0A00)
target_compile_options(android-run PRIVATE $<$<COMPILE_LANGUAGE:CXX>:-Wall -Wextra -Wno-format
    -Wno-missing-field-initializers -g -fno-exceptions -mfsgsbase -mfxsr -mno-avx>)
target_link_options(android-run PRIVATE -static)
target_link_libraries(android-run PRIVATE advapi32 cfgmgr32 comdlg32 crypt32 dwmapi gdi32 iphlpapi mfuuid ole32 oleaut32 runtimeobject shell32 synchronization taskschd uuid user32 ws2_32)

# What a person opens; it starts android-run without a console.
# (icon.ico comes from setup/make_icon.py.)
if(EXISTS ${CMAKE_SOURCE_DIR}/icon.ico)
  add_executable(Android WIN32 open.cc open.rc)
  target_compile_definitions(Android PRIVATE UNICODE _UNICODE _WIN32_WINNT=0x0A00)
  target_compile_options(Android PRIVATE $<$<COMPILE_LANGUAGE:CXX>:-Wall -Wextra -fno-exceptions>)
  target_link_options(Android PRIVATE -static -municode)
  target_link_libraries(Android PRIVATE shell32 user32)
endif()
