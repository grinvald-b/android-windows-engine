// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// Signals that come while a thread computes and makes no system call.  Its handler runs at any
// moment, and after that all goes on as if nothing had been.
#include <pthread.h>
#include <setjmp.h>
#include <signal.h>
#include <stdatomic.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/time.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>

enum { kSignals = 300 };
static volatile sig_atomic_t heard, on_its_stack;
static __thread volatile uint64_t mine, others;
static char* stack;
static int wide;
static atomic_int done;
static sigjmp_buf back;

static void Repeat(int first, int every) {  // in ms
  const struct itimerval t = {{0, every * 1000}, {0, first * 1000}};
  setitimer(ITIMER_REAL, &t, NULL);
}
static void On(int signal, void (*handler)(int), int flags) {
  struct sigaction a;
  memset(&a, 0, sizeof a);
  a.sa_handler = handler;
  a.sa_flags = flags;
  sigaction(signal, &a, NULL);
}

static void Count(int signal) {
  (void)signal;
  heard++;
}
static void JumpBack(int signal) { siglongjmp(back, signal); }
static void Leave(int signal) { _exit(signal); }

// It uses all that the program uses too.
__attribute__((target("avx2"))) static void ClearWide(void) {
  __asm__ volatile("vpcmpeqd %%ymm0, %%ymm0, %%ymm0\n vmovdqa %%ymm0, %%ymm1\n vmovdqa %%ymm0, %%ymm7\n vmovdqa %%ymm0, %%ymm15\n"
                   "vzeroall" ::: "xmm0", "xmm1", "xmm2", "xmm3", "xmm4", "xmm5", "xmm6", "xmm7", "xmm8", "xmm9", "xmm10",
                   "xmm11", "xmm12", "xmm13", "xmm14", "xmm15");
}
static void Disturb(int signal) {
  const char here = 0;
  on_its_stack = &here >= stack && &here < stack + (64 << 10);
  others += signal;
  if (wide) ClearWide();
  __asm__ volatile("xorps %%xmm0, %%xmm0\n xorps %%xmm9, %%xmm9\n fninit\n xor %%eax, %%eax" ::: "rax", "xmm0", "xmm9", "cc");
  heard++;
}

// Sums with a carry from one instruction to the next, and more numbers than there are registers.
static uint64_t Whole(int rounds) {
  unsigned __int128 a = 1, b = ((unsigned __int128)7 << 64) | 5, c = 3;
  uint64_t x = 11, y = 13, z = 17, w = 19;
  for (int i = 0; i < rounds; i++) {
    a += b * 0x9E3779B97F4A7C15ull;
    b += a ^ c;
    c += b + x;
    x = (x ^ (x >> 7)) * 31 + y;
    y = (y << 9 | y >> 55) + z;
    z ^= w + (uint64_t)(a >> 64);
    w += x < y ? z : x;
    mine++;
  }
  return (uint64_t)(a >> 64) ^ (uint64_t)b ^ (uint64_t)c ^ x ^ y ^ z ^ w;
}

typedef uint64_t Four __attribute__((vector_size(32)));
__attribute__((target("avx2"))) static uint64_t Vectors(int rounds) {
  Four a = {1, 2, 3, 4}, b = {5, 6, 7, 8}, c = {9, 10, 11, 12}, d = {13, 14, 15, 16}, e = a + c, f = b + d, g = a ^ d, h = b ^ c;
  for (int i = 0; i < rounds; i++) {
    a += b, b ^= c << 7, c += d, d ^= a >> 3;
    e += f, f ^= g << 5, g += h, h ^= e >> 9;
    a ^= h, e += d;
  }
  a ^= b ^ c ^ d ^ e ^ f ^ g ^ h;
  return a[0] ^ a[1] * 3 ^ a[2] * 5 ^ a[3] * 7;
}

static double Halves(int rounds) {
  double a = 1, b = 0.5;
  long double c = 1;
  for (int i = 1; i <= rounds; i++) a += b / i, b = -b * 0.999, c += 1 / (long double)(i * 3 + 1);
  return a + (double)c;
}

static void* Send(void* to) {
  while (!done) {
    pthread_kill(*(pthread_t*)to, SIGUSR1);
    usleep(200);
  }
  return NULL;
}

static void Undisturbed(void) {
  const uint64_t whole = Whole(20000), vectors = wide ? Vectors(20000) : 0;
  const double halves = Halves(5000);
  stack = mmap(NULL, 64 << 10, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
  const stack_t other = {.ss_sp = stack, .ss_size = 64 << 10};
  sigaltstack(&other, NULL);
  On(SIGUSR1, Disturb, SA_ONSTACK | SA_RESTART);
  pthread_t self = pthread_self(), thread;
  heard = 0, mine = 0;
  pthread_create(&thread, NULL, Send, &self);
  int wrong = 0;
  uint64_t rounds = 0;
  while (heard < kSignals) {
    wrong += Whole(20000) != whole;
    wrong += wide && Vectors(20000) != vectors;
    wrong += Halves(5000) != halves;
    rounds += 20000;
  }
  done = 1;
  pthread_join(thread, NULL);
  On(SIGUSR1, SIG_IGN, 0);
  printf("undisturbed: %d wrong, all counted: %d, on its stack: %d, own of the thread: %d\n", wrong, mine == rounds,
         (int)on_its_stack, others == (uint64_t)heard * SIGUSR1);
}

// Its handler mends an error, and what the program had in its registers is there as before.
static char* closed;
static volatile sig_atomic_t trapped;
static void Trapped(int signal) {
  (void)signal;
  trapped++;
}
static void Mend(int signal) {
  (void)signal;
  if (wide) ClearWide();
  mprotect(closed, 4096, PROT_READ | PROT_WRITE);
  heard++;
}
__attribute__((target("avx2"))) static int Kept(void) {
  const Four a = {0x1111111111111111, 0x2222222222222222, 0x3333333333333333, 0x4444444444444444};
  Four x, y;
  uint64_t word = 1;
  __asm__ volatile("vmovdqu %3, %%ymm3\n vpaddq %%ymm3, %%ymm3, %%ymm12\n mov (%4), %0\n vmovdqu %%ymm3, %1\n vmovdqu %%ymm12, %2\n"
                   "vzeroupper" : "=&r"(word), "=m"(x), "=m"(y) : "m"(a), "r"(closed) : "xmm3", "xmm12");
  return word == 0 && memcmp(&x, &a, 32) == 0 && y[0] == 2 * a[0] && y[1] == 2 * a[1] && y[2] == 2 * a[2] && y[3] == 2 * a[3];
}
static void Mended(void) {
  closed = mmap(NULL, 4096, PROT_NONE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
  On(SIGSEGV, Mend, SA_ONSTACK);
  heard = 0;
  int kept = 0;
  for (int i = 0; i < 100; i++) {
    mprotect(closed, 4096, PROT_NONE);
    if (wide) kept += Kept();
    else kept += *(volatile uint64_t*)closed == 0;
  }
  printf("mended %d times, %d of them with all that was there\n", (int)heard, kept);

  // The same while other signals come all the time, and with breakpoints, after which the program goes on.
  On(SIGTRAP, Trapped, SA_ONSTACK);
  On(SIGUSR1, Disturb, SA_ONSTACK | SA_RESTART);
  pthread_t self = pthread_self(), thread;
  done = 0, kept = 0;
  pthread_create(&thread, NULL, Send, &self);
  const int first = heard;
  int rounds = 0;
  for (; rounds < 3000 || heard < first + 3000 + kSignals; rounds++) {
    mprotect(closed, 4096, PROT_NONE);
    if (wide) kept += Kept();
    else kept += *(volatile uint64_t*)closed == 0;
    __asm__ volatile("int3");
  }
  done = 1;
  pthread_join(thread, NULL);
  On(SIGUSR1, SIG_IGN, 0);
  On(SIGTRAP, SIG_DFL, 0);
  On(SIGSEGV, SIG_DFL, 0);
  printf("amid other signals: all mended %d, all trapped %d\n", kept == rounds, trapped == rounds);
}

int main(void) {
  __builtin_cpu_init();
  wide = __builtin_cpu_supports("avx2") != 0;

  On(SIGALRM, Count, 0);
  Repeat(5, 5);
  while (heard < 20) {}
  Repeat(0, 0);
  printf("a timer is heard\n");
  heard = 0;
  struct timespec from, now, worked[2];
  clock_gettime(CLOCK_MONOTONIC, &from);
  clock_gettime(CLOCK_THREAD_CPUTIME_ID, &worked[0]);
  Repeat(5, 5);
  do clock_gettime(CLOCK_MONOTONIC, &now);
  while ((now.tv_sec - from.tv_sec) * 1000 + (now.tv_nsec - from.tv_nsec) / 1000000 < 500);
  Repeat(0, 0);
  clock_gettime(CLOCK_THREAD_CPUTIME_ID, &worked[1]);
  // While others have its processor it can hear nothing, and what came meanwhile is one signal.  But as long as it
  // works, the ring may not wait: neither for the clock of Windows nor for a processor.
  const int ms = (int)((worked[1].tv_sec - worked[0].tv_sec) * 1000 + (worked[1].tv_nsec - worked[0].tv_nsec) / 1000000);
  if (ms > 0 && heard * 5 * 10 > ms * 7) printf("and in time\n");
  else printf("%d times in half a second, with %d ms of work\n", (int)heard, ms);

  Undisturbed();
  Mended();

  On(SIGALRM, JumpBack, SA_NODEFER);
  volatile int times = 0;
  if (sigsetjmp(back, 1)) times++;
  if (times < 3) {
    Repeat(10, 0);
    for (volatile int i = 0;; i++) {}
  }
  printf("out of a loop without an end: %d times\n", times);
  fflush(stdout);

  // A process that computes: it stops, goes on, and leaves as its handler says.
  atomic_int* shared = mmap(NULL, 4096, PROT_READ | PROT_WRITE, MAP_SHARED | MAP_ANONYMOUS, -1, 0);
  const pid_t pid = fork();
  if (pid == 0) {
    On(SIGTERM, Leave, 0);
    for (;;) atomic_fetch_add(shared, 1);
  }
  int status = 0;
  while (*shared == 0) usleep(1000);
  kill(pid, SIGSTOP);
  const int stops = waitpid(pid, &status, WUNTRACED) == pid && WIFSTOPPED(status);
  const int before = *shared;
  usleep(30000);
  const int stands = *shared == before;
  kill(pid, SIGCONT);
  const int goes_on = waitpid(pid, &status, WCONTINUED) == pid && WIFCONTINUED(status);
  while (*shared == before) usleep(1000);
  kill(pid, SIGTERM);
  waitpid(pid, &status, 0);
  printf("a busy child stops %d, stands %d, goes on %d, ends %x\n", stops, stands, goes_on, status);
  return 0;
}
