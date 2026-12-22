// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// Prints the address of every instruction in the code sections of an ELF file,
// as our decoder sees them.  CI compares this with llvm-objdump.

#include <elf.h>
#include <stdio.h>

#include <vector>

#include "../runtime/x86.h"

int main(int, char** argv) {
  FILE* f = fopen(argv[1], "rb");
  std::vector<uint8_t> d;
  uint8_t buffer[65536];
  for (size_t n; (n = fread(buffer, 1, sizeof buffer, f)) > 0;) d.insert(d.end(), buffer, buffer + n);
  auto* e = reinterpret_cast<Elf64_Ehdr*>(d.data());
  auto* s = reinterpret_cast<Elf64_Shdr*>(d.data() + e->e_shoff);
  for (int i = 0; i < e->e_shnum; i++) {
    if (!(s[i].sh_flags & SHF_EXECINSTR) || s[i].sh_type != SHT_PROGBITS) continue;
    for (uint64_t at = 0; at < s[i].sh_size;) {
      Insn insn;
      const uint8_t* p = d.data() + s[i].sh_offset + at;
      bool ok = Decode(p, s[i].sh_size - at, &insn);
      const char* what = !ok ? "bad"
                         : insn.map == 1 && !insn.vex && insn.opcode == 5 ? "syscall"
                         : insn.segment == 0x65                          ? "gs"
                                                                         : "";
      printf("%llx %s\n", static_cast<unsigned long long>(s[i].sh_addr + at), what);
      at += ok ? insn.length : 1;
    }
  }
  return 0;
}
