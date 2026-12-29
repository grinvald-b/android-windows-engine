// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// Code for ARM64.  Each function uses another part of what a translator must do.
// (Built for x86-64 too, for an app that has both: that must not be translated.)
#ifdef __aarch64__
#include <arm_neon.h>
constexpr char kKind[] = "ARM64 code, ";
#else
constexpr char kKind[] = "x86-64 code, ";
#endif
#include <jni.h>
#include <math.h>
#include <pthread.h>
#include <setjmp.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/auxv.h>
#include <sys/utsname.h>
#include <unistd.h>

#include <atomic>
#include <charconv>
#include <fstream>
#include <mutex>
#include <string>

#include "base.h"

#define JNI(type, name) extern "C" JNIEXPORT type JNICALL Java_org_example_arm_ArmActivity_##name

static JavaVM* g_vm;
static jclass g_class;

static jlong Registered(JNIEnv*, jclass, jlong a, jlong b) { return a * b; }

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void*) {
  g_vm = vm;
  JNIEnv* env;
  if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) return -1;
  g_class = static_cast<jclass>(env->NewGlobalRef(env->FindClass("org/example/arm/ArmActivity")));
  const JNINativeMethod methods[] = {{"registered", "(JJ)J", reinterpret_cast<void*>(Registered)}};
  return env->RegisterNatives(g_class, methods, 1) == 0 ? JNI_VERSION_1_6 : -1;
}

JNI(jint, add)(JNIEnv*, jclass, jint a, jint b) {
  int64_t result = a + b;
#ifdef __aarch64__
  // An instruction that no other processor has: back to front, twice.
  asm("add %w0, %w1, %w2\n rbit %w0, %w0\n rbit %w0, %w0" : "=&r"(result) : "r"(a), "r"(b));
#endif
  return static_cast<jint>(result);
}

JNI(jstring, machine)(JNIEnv* env, jclass) {
  utsname name;
  uname(&name);
  return env->NewStringUTF((std::string(kKind) + name.machine).c_str());
}

JNI(jlong, primes)(JNIEnv*, jclass, jint below) { return base_count_primes(below); }
JNI(jint, caught)(JNIEnv*, jclass, jint what) { return base_catch(what); }

// More than fit in registers, of each kind.
JNI(jdouble, many)(JNIEnv*, jclass, jint a, jlong b, jfloat c, jdouble d, jshort e, jbyte f, jboolean g, jchar h,
                   jint i, jlong j, jfloat k, jdouble l, jfloat m, jdouble n, jfloat o, jdouble p, jfloat q, jdouble r,
                   jint s) {
  return a + b * 2.0 + c * 3.0 + d * 4 + e * 5 + f * 6 + g * 7 + h * 8 + i * 9 + j * 10.0 + k * 11.0 + l * 12 +
         m * 13.0 + n * 14 + o * 15.0 + p * 16 + q * 17.0 + r * 18 + s * 19.0;
}

JNI(jint, callBack)(JNIEnv* env, jclass type, jint times) {
  jmethodID square = env->GetStaticMethodID(type, "square", "(I)I");
  jint sum = 0;
  for (jint i = 1; i <= times; i++) sum += env->CallStaticIntMethod(type, square, i);
  return sum;
}

JNI(jstring, text)(JNIEnv* env, jclass, jstring given) {
  const char* words = env->GetStringUTFChars(given, nullptr);
  char line[200];
  snprintf(line, sizeof line, "%s|%zu|%.3f", words, strlen(words), 2.5);
  env->ReleaseStringUTFChars(given, words);
  return env->NewStringUTF(line);
}

JNI(void, reverse)(JNIEnv* env, jclass, jintArray array) {
  jint size = env->GetArrayLength(array), *data = env->GetIntArrayElements(array, nullptr);
  for (int i = 0; i < size / 2; i++) std::swap(data[i], data[size - 1 - i]);
  env->ReleaseIntArrayElements(array, data, 0);
}

JNI(jfloat, neon)(JNIEnv*, jclass) {
#ifdef __aarch64__
  float a[64], b[64];
  for (int i = 0; i < 64; i++) a[i] = i, b[i] = 0.5f;
  float32x4_t sum = vdupq_n_f32(0);
  for (int i = 0; i < 64; i += 4) sum = vfmaq_f32(sum, vld1q_f32(a + i), vld1q_f32(b + i));
  uint8x16_t bytes = vdupq_n_u8(200);
  uint16x8_t wide = vaddl_u8(vget_low_u8(bytes), vget_high_u8(bytes));  // 400 in each
  return vaddvq_f32(sum) + vaddvq_u16(wide);                            // 1008 + 3200
#else
  return 1008 + 3200;
#endif
}

static std::atomic<int64_t> g_count;
static thread_local int t_own;
JNI(jlong, threads)(JNIEnv*, jclass) {
  g_count = 0;
  pthread_t all[4];
  for (auto& t : all) {
    pthread_create(&t, nullptr, [](void*) -> void* {
      for (int i = 0; i < 100000; i++) g_count.fetch_add(1), t_own++;
      g_count += t_own == 100000;
      return nullptr;
    }, nullptr);
  }
  for (auto& t : all) pthread_join(t, nullptr);
  return g_count;  // 400004
}

// A thread of native code calls Java.
JNI(jint, attached)(JNIEnv*, jclass) {
  static jint result;
  pthread_t t;
  pthread_create(&t, nullptr, [](void*) -> void* {
    JNIEnv* env;
    g_vm->AttachCurrentThread(&env, nullptr);
    result = env->CallStaticIntMethod(g_class, env->GetStaticMethodID(g_class, "square", "(I)I"), 12);
    g_vm->DetachCurrentThread();
    return nullptr;
  }, nullptr);
  pthread_join(t, nullptr);
  return result;
}

static sigjmp_buf g_back;
static uintptr_t g_where;
JNI(jlong, fault)(JNIEnv*, jclass) {
  struct sigaction action = {}, old;
  action.sa_flags = SA_SIGINFO;
  action.sa_sigaction = [](int, siginfo_t* info, void*) {
    g_where = reinterpret_cast<uintptr_t>(info->si_addr);
    siglongjmp(g_back, 1);
  };
  sigaction(SIGSEGV, &action, &old);
  if (sigsetjmp(g_back, 1) == 0) *reinterpret_cast<volatile int*>(0x1230) = 1;
  sigaction(SIGSEGV, &old, nullptr);
  return g_where;
}

JNI(void, complain)(JNIEnv* env, jclass, jstring why) {
  const char* words = env->GetStringUTFChars(why, nullptr);
  env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), words);
  env->ReleaseStringUTFChars(why, words);
}

JNI(jstring, file)(JNIEnv* env, jclass, jstring path) {
  const char* name = env->GetStringUTFChars(path, nullptr);
  FILE* f = fopen(name, "w+");
  char line[64] = "";
  if (f) {
    fprintf(f, "from ARM64 %d\n", 64);
    rewind(f);
    if (fgets(line, sizeof line, f)) line[strcspn(line, "\n")] = 0;
    fclose(f);
  }
  env->ReleaseStringUTFChars(path, name);
  return env->NewStringUTF(line);
}

// Work for a clock: numbers, floating point and memory.
JNI(jdouble, work)(JNIEnv*, jclass, jint rounds) {
  double sum = 0;
  uint32_t x = 1;
  static double table[1024];
  for (int i = 0; i < rounds; i++) {
    x = x * 1664525 + 1013904223;
    table[x & 1023] += sqrt(double(x >> 8));
    sum += table[(x >> 10) & 1023] * 1e-6;
  }
  return sum;
}

// Numbers as words, in the ways of C and of C++, on several threads at once: every one has to be the same number again
// when it is read, and nothing may stand still.  (An app that wrote "3.J" stopped by that.)
struct Writer {
  std::atomic<int64_t> count{0};
  std::atomic<const char*> does{"starts"};
  std::atomic<double> value{0};
  std::atomic<bool> ended{false};
  int number;
};
static std::atomic<bool> g_stop;
static std::mutex g_wrong_lock;
static std::string g_wrong;

static void Look(const char* how, const char* text, double value) {
  char* end;
  const double again = strtod(text, &end);
  if (again == value && !*end && text[strspn(text, "0123456789.e+-")] == 0) return;
  std::lock_guard<std::mutex> hold(g_wrong_lock);
  if (g_wrong.size() < 600) g_wrong += std::string(", ") + how + " " + text;
}

static void* Write(void* which) {
  Writer& w = *static_cast<Writer*>(which);
  uint64_t x = 88172645463325252ull + w.number;
  while (!g_stop) {
    x ^= x << 13, x ^= x >> 7, x ^= x << 17;
    // Tenths, as a part of a hundred is written; parts of one; and any at all.
    const int kind = w.count % 3;
    const double value = kind == 0 ? double(x % 3600) / 10 : kind == 1 ? double(x >> 11) / 9007199254740992.0 : double(int64_t(x)) * 1e-9;
    w.value = value;
    char text[64];
    w.does = "printf";
    snprintf(text, sizeof text, "%.17g", value);
    w.does = "strtod";
    Look("printf", text, value);
    w.does = "to_chars";
    *std::to_chars(text, text + 63, value).ptr = 0;
    w.does = "strtod after to_chars";
    Look("to_chars", text, value);
    // Digit by digit, as many programs do it themselves.
    w.does = "digits";
    uint32_t left = static_cast<uint32_t>(x >> 40);
    snprintf(text, sizeof text, "%u", left);
    char own[16], *p = own + 15;
    for (*p = 0; left || !*p; left /= 10) *--p = static_cast<char>('0' + left % 10);
    if (strcmp(p, text) != 0) Look("digits", (std::string(p) + "!=" + text).c_str(), 0);
    w.count++;
  }
  w.ended = true;
  return nullptr;
}

static std::atomic<int64_t> g_written;  // how many numbers the last call did

JNI(jlong, written)(JNIEnv*, jclass) { return g_written; }

JNI(jstring, words)(JNIEnv* env, jclass, jint milliseconds, jint threads) {
  static Writer all[4];
  g_stop = false, g_wrong.clear();
  for (int n = 0; n < threads; n++) {
    all[n].number = n, all[n].count = 0, all[n].ended = false;
    pthread_t t;
    pthread_create(&t, nullptr, Write, &all[n]);
    pthread_detach(t);
  }
  usleep(milliseconds * 1000);
  g_stop = true;
  std::string said;
  int64_t count = 0;
  g_written = 0;
  for (int n = 0; n < threads; n++) {
    for (int i = 0; i < 300 && !all[n].ended; i++) usleep(10000);
    count += all[n].count;
    if (all[n].ended) continue;
    char line[200];
    snprintf(line, sizeof line, ", thread %d stands still after %lld at %s of %a", n, static_cast<long long>(all[n].count), all[n].does.load(), all[n].value.load());
    said += line;
  }
  g_written = count;
  std::lock_guard<std::mutex> hold(g_wrong_lock);
  return env->NewStringUTF(((count > 1000 ? "right" : "too few: " + std::to_string(count)) + said + g_wrong).c_str());
}

// How many processors /proc/cpuinfo tells of, and whether it has every ability that the system tells the program of
// when it starts.  (The translator writes the file itself, and more into it than it tells the program: evtstrm, fphp...)
JNI(jstring, processors)(JNIEnv* env, jclass) {
  std::ifstream file("/proc/cpuinfo");
  int count = 0;
  std::string wrong;
  for (std::string line; std::getline(file, line);) {
    if (line.compare(0, 9, "processor") == 0) count++;
#ifdef __aarch64__
    if (line.compare(0, 8, "Features") != 0 || count != 1) continue;
    static const char* const kNames[] = {"fp", "asimd", "evtstrm", "aes", "pmull", "sha1", "sha2", "crc32", "atomics"};
    for (int i = 0; i < 9; i++) {
      const bool has = getauxval(AT_HWCAP) >> i & 1, said = (line + " ").find(std::string(" ") + kNames[i] + " ") != std::string::npos;
      if (has && !said) wrong += std::string(", not so: ") + kNames[i];
    }
#endif
  }
  return env->NewStringUTF((std::to_string(count) + " processors" + wrong).c_str());
}

// Every ability that one of the two knows, and which of them: what the program is told when it starts (getauxval),
// and the line Features of /proc/cpuinfo.
JNI(jstring, abilities)(JNIEnv* env, jclass) {
  std::string result;
#ifdef __aarch64__
  // The bits of AT_HWCAP in the order of Linux (arch/arm64/include/uapi/asm/hwcap.h).
  static const char* const kNames[] = {"fp", "asimd", "evtstrm", "aes", "pmull", "sha1", "sha2", "crc32", "atomics", "fphp",
      "asimdhp", "cpuid", "asimdrdm", "jscvt", "fcma", "lrcpc", "dcpop", "sha3", "sm3", "sm4", "asimddp", "sha512", "sve",
      "asimdfhm", "dit", "uscat", "ilrcpc", "flagm", "ssbs", "sb", "paca", "pacg"};
  std::string features;
  std::ifstream file("/proc/cpuinfo");
  for (std::string line; features.empty() && std::getline(file, line);) {
    if (line.compare(0, 8, "Features") == 0) features = line.substr(line.find(':') + 1) + " ";
  }
  std::string both, told, said;
  for (int i = 0; i < 32; i++) {
    const std::string name = std::string(" ") + kNames[i] + " ";
    const size_t at = features.find(name);
    const bool has = getauxval(AT_HWCAP) >> i & 1;
    if (at != std::string::npos) features.erase(at, name.size() - 1);
    if (has || at != std::string::npos) (has && at != std::string::npos ? both : has ? told : said) += std::string(" ") + kNames[i];
  }
  result = "both:" + both + "; only getauxval:" + told + "; only cpuinfo:" + said + "; names not known here:" + features;
#endif
  return env->NewStringUTF(result.c_str());
}
