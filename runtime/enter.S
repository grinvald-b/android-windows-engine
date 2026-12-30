// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// The way between Android code and ours.  Offsets are those of struct Thread.
//
// Windows finds no way back through Android code when something fails in one of
// its libraries, and would end the process without a word.  So it gets to
// GateFault (signal.cc) at the last frame of ours.

        .text
        .globl  SyscallEntry
        .globl  EnterGuest

// From a "syscall": %rcx is the Thread and %r11 the return address, both of
// which the instruction itself would change.  Our side runs on the Windows
// stack of the thread, and every register is kept, as Linux does.
        .p2align 4
        .seh_proc SyscallEntry
SyscallEntry:
        .seh_handler GateFault, @except
        movq    %rax, 32(%rcx)
        movq    %rbx, 40(%rcx)
        movq    %r11, 48(%rcx)
        movq    %rdx, 56(%rcx)
        movq    %rsi, 64(%rcx)
        movq    %rdi, 72(%rcx)
        movq    %rbp, 80(%rcx)
        movq    %rsp, 88(%rcx)
        movq    %r8, 96(%rcx)
        movq    %r9, 104(%rcx)
        movq    %r10, 112(%rcx)
        movq    %r12, 128(%rcx)
        movq    %r13, 136(%rcx)
        movq    %r14, 144(%rcx)
        movq    %r15, 152(%rcx)
        movq    %r11, 160(%rcx)
        fxsave64 192(%rcx)
        movq    8(%rcx), %rsp
        pushfq
        popq    168(%rcx)
        cld
        movq    168(%rcx), %rax
        movq    %rax, 120(%rcx)
        movq    %rcx, %rbx
        subq    $32, %rsp
        .seh_stackalloc 32
        .seh_endprologue
        callq   HandleSyscall

RestoreGuest:                           // %rbx is the Thread
        movq    %rbx, %rcx
        .seh_endproc
        fxrstor64 192(%rcx)
        movq    16(%rcx), %rax
        wrfsbase %rax
        cmpb    $0, g_shake(%rip)       // a test: as if Windows cleared it at once
        je      3f
        xorl    %eax, %eax
        wrfsbase %rax
3:      cmpq    $0, 176(%rcx)
        jne     1f
        movq    32(%rcx), %rax
        movq    40(%rcx), %rbx
        movq    56(%rcx), %rdx
        movq    64(%rcx), %rsi
        movq    72(%rcx), %rdi
        movq    80(%rcx), %rbp
        movq    96(%rcx), %r8
        movq    104(%rcx), %r9
        movq    112(%rcx), %r10
        movq    128(%rcx), %r12
        movq    136(%rcx), %r13
        movq    144(%rcx), %r14
        movq    152(%rcx), %r15
        movq    160(%rcx), %r11
        movq    88(%rcx), %rsp
        jmpq    *%r11
1:      cmpq    $2, 176(%rcx)
        jne     2f
        movl    184(%rcx), %eax
        movl    188(%rcx), %edx
        xrstor64 704(%rcx)
2:      movq    $0, 176(%rcx)
        pushq   168(%rcx)
        popfq                           // only "mov" from here
        movq    160(%rcx), %r11
        movq    %r11, %gs:0x1480+8*63
        movq    32(%rcx), %rax
        movq    40(%rcx), %rbx
        movq    56(%rcx), %rdx
        movq    64(%rcx), %rsi
        movq    72(%rcx), %rdi
        movq    80(%rcx), %rbp
        movq    96(%rcx), %r8
        movq    104(%rcx), %r9
        movq    112(%rcx), %r10
        movq    120(%rcx), %r11
        movq    128(%rcx), %r12
        movq    136(%rcx), %r13
        movq    144(%rcx), %r14
        movq    152(%rcx), %r15
        movq    88(%rcx), %rsp
        movq    48(%rcx), %rcx
        jmpq    *%gs:0x1480+8*63

// Calls a function of Windows, whose address is in %r11, from Android code that
// already used the calling convention of Windows.  The function gets the
// Windows stack of the thread, with up to 12 parameters from the other one.
        .globl  HostGate
        .p2align 4
        .seh_proc HostGate
HostGate:
        .seh_handler GateFault, @except
        pushq   %rbp
        movq    %rsp, %rbp
        movq    %gs:0x1480+8*60, %r10
        movq    8(%r10), %rsp
        subq    $0xF0, %rsp
        .seh_stackalloc 0xF0
        .seh_endprologue
        movq    %rcx, 0x80(%rsp)        // the parameters, while GateEnter waits for its turn
        movq    %rdx, 0x88(%rsp)
        movq    %r8, 0x90(%rsp)
        movq    %r9, 0x98(%rsp)
        movq    %r11, 0xA0(%rsp)
        movaps  %xmm0, 0xB0(%rsp)
        movaps  %xmm1, 0xC0(%rsp)
        movaps  %xmm2, 0xD0(%rsp)
        movaps  %xmm3, 0xE0(%rsp)
        movq    %r11, %rcx
        leaq    0x80(%rsp), %rdx
        callq   GateEnter
        movq    0x80(%rsp), %rcx
        movq    0x88(%rsp), %rdx
        movq    0x90(%rsp), %r8
        movq    0x98(%rsp), %r9
        movq    0xA0(%rsp), %r11
        movaps  0xB0(%rsp), %xmm0
        movaps  0xC0(%rsp), %xmm1
        movaps  0xD0(%rsp), %xmm2
        movaps  0xE0(%rsp), %xmm3
        .set    i, 0
        .rept   12
        movq    0x30+8*i(%rbp), %rax
        movq    %rax, 0x20+8*i(%rsp)
        .set    i, i+1
        .endr
        callq   *%r11
        movq    %rax, 0x80(%rsp)
        movaps  %xmm0, 0xB0(%rsp)
        callq   GateLeave
        movq    0x80(%rsp), %rax
        movaps  0xB0(%rsp), %xmm0
        movq    %gs:0x1480+8*60, %r10
        movq    16(%r10), %r10
        wrfsbase %r10                   // cleared if Windows did something else in between
        movq    %rbp, %rsp
        popq    %rbp
        retq
        .seh_endproc

// long OnHostStack(Thread*, void* argument, long (*function)(Thread*, void*)): Windows tells of an
// error on the stack where it happened.  That is memory of the program, which may be away while
// the thread waits for its turn: so it waits on its Windows stack.
        .globl  OnHostStack
        .p2align 4
        .seh_proc OnHostStack
OnHostStack:
        pushq   %rbp
        .seh_pushreg %rbp
        movq    %rsp, %rbp
        .seh_setframe %rbp, 0
        .seh_endprologue
        movq    8(%rcx), %rsp
        subq    $32, %rsp
        callq   *%r8
        movq    %rbp, %rsp
        popq    %rbp
        retq
        .seh_endproc

        .globl  LeaveGuest
        .p2align 4
LeaveGuest:                             // (its other registers are in the Thread already)
        cld
        movq    %gs:0x1480+8*60, %rcx
        fxsave64 192(%rcx)
        movl    184(%rcx), %eax
        movl    188(%rcx), %edx
        testl   %eax, %eax
        jz      1f
        xsave64 704(%rcx)
1:      movq    8(%rcx), %rsp
        movq    %rcx, %rbx
        subq    $32, %rsp
        callq   Interrupted
        jmp     RestoreGuest

// void EnterGuest(Thread*): starts Android code, and never returns.
        .p2align 4
EnterGuest:
        movq    %rcx, %rbx
        andq    $-16, %rsp
        movq    %rsp, 8(%rcx)
        movq    $1, 176(%rcx)
        jmp     RestoreGuest
