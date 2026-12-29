// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// The keeper of keys: AndroidKeyStore for apps, outside of their boxes.  A phone has a chip for it.  Here the process
// that watches over a box has the keys, and an app only says what is to be done with one: it never has the key itself,
// it cannot use a key for something else than it was made for, and it cannot say by itself that the person was there.
// framework/java/engine/Keys.java speaks with this, in the words of Android.
//
// The rules and what is said when they are broken are those of KeyMint and keystore2 in AOSP (common/src/tag.rs,
// keystore2/src/enforcements.rs).  The cryptography is that of BoringSSL, as in Android.
//
// This keeps the keys from the app, from other apps, from other accounts of Windows and from whoever has a copy of the
// disk.  It does not keep them from other programs of the same person, whom Windows trusts.  Apps are told "software".
#include "engine.h"

#include <openssl/aead.h>
#include <openssl/bn.h>
#include <openssl/bytestring.h>
#include <openssl/cipher.h>
#include <openssl/digest.h>
#include <openssl/ec.h>
#include <openssl/ec_key.h>
#include <openssl/ecdsa.h>
#include <openssl/evp.h>
#include <openssl/hmac.h>
#include <openssl/mem.h>
#include <openssl/nid.h>
#include <openssl/rand.h>
#include <openssl/rsa.h>
#include <openssl/sha.h>
#include <time.h>

#include <algorithm>
#include <functional>
#include <map>
#include <memory>

namespace {

// What comes of a question.  Keys.java has the names of Android for these, in the same order.
enum Said : uint32_t {
  kGood, kSystemError, kNotFound, kCorrupted, kInvalidated, kTooMuch, kOlder,
  kUnsupportedPurpose, kIncompatiblePurpose, kUnsupportedAlgorithm, kUnsupportedSize, kUnsupportedMode, kIncompatibleMode,
  kUnsupportedMac, kUnsupportedPadding, kIncompatiblePadding, kUnsupportedDigest, kIncompatibleDigest, kInputLength,
  kNotYet, kExpired, kNobody, kNoHandle, kNotVerified, kInvalidKey, kInvalidArgument, kMissingNonce, kInvalidNonce,
  kMissingMac, kNonceProhibited, kInvalidMac, kMissingLeastMac, kUnsupportedLeastMac, kUnsupportedMask, kIncompatibleMask,
  kUnknown,
};

// Tags of KeyMint: the kind of value, and a number.
enum Tag : uint32_t {
  kPurpose = 0x20000001, kAlgorithm = 0x10000002, kKeySize = 0x30000003, kBlockMode = 0x20000004, kDigest = 0x20000005,
  kPadding = 0x20000006, kCallerNonce = 0x70000007, kLeastMac = 0x30000008, kCurve = 0x1000000A, kExponent = 0x500000C8,
  kMaskDigest = 0x200000CB, kActiveFrom = 0x60000190, kMakesUntil = 0x60000191, kOpensUntil = 0x60000192,
  kUses = 0x30000195, kSecureId = 0xA00001F6, kAuthType = 0x100001F8, kAuthTimeout = 0x300001F9, kNoAuth = 0x700001F7, kUnlocked = 0x700001FD, kOrigin = 0x100002BE,
  kNonce = 0x900003E9, kMacLength = 0x300003EB, kSerial = 0x800003EE, kSubject = 0x900003EF, kNotBefore = 0x600003F0,
  kNotAfter = 0x600003F1,
};
enum { kRsa = 1, kEc = 3, kAes = 32, kTripleDes = 33, kHmac = 128 };
enum { kEncrypt = 0, kDecrypt = 1, kSign = 2, kWrap = 5, kAgree = 6 };
enum { kEcb = 1, kCbc = 2, kCtr = 3, kGcm = 32 };
enum { kNoPadding = 1, kOaep = 2, kPss = 3, kPkcs1Encrypt = 4, kPkcs1Sign = 5, kPkcs7 = 64 };
enum { kNoDigest = 0, kMd5 = 1, kSha1 = 2, kSha224 = 3, kSha256 = 4, kSha384 = 5, kSha512 = 6 };
enum { kP224 = 0, kP256 = 1, kP384 = 2, kP521 = 3, k25519 = 4 };

constexpr size_t kMost = 0x8000;       // that keystore2 takes at once
constexpr size_t kMostHeld = 1 << 20;  // of what is needed as a whole
constexpr size_t kMostUses = 64;       // that are open at once; then the oldest ends, as in keystore2

// ---------------------------------------------------------------- bytes
struct Out {
  std::string all;
  void Number(uint32_t n) { all.append(reinterpret_cast<const char*>(&n), 4); }
  void Long(uint64_t n) { all.append(reinterpret_cast<const char*>(&n), 8); }
  void Bytes(const std::string& s) {
    Number(static_cast<uint32_t>(s.size()));
    all += s;
  }
};

struct In {
  const std::string& all;
  size_t at = 0;
  bool good = true;
  bool Take(void* to, size_t n) {
    good = good && all.size() - at >= n;
    if (good) memcpy(to, all.data() + at, n);
    if (good) at += n;
    return good;
  }
  uint32_t Number() {
    uint32_t n = 0;
    Take(&n, 4);
    return good ? n : 0;
  }
  uint64_t Long() {
    uint64_t n = 0;
    Take(&n, 8);
    return good ? n : 0;
  }
  std::string Bytes() {
    const uint32_t n = Number();
    good = good && all.size() - at >= n;
    if (!good) return "";
    at += n;
    return all.substr(at - n, n);
  }
};

// Something that nobody finds in memory afterwards.
struct Secret {
  std::string s;
  Secret() = default;
  explicit Secret(std::string from) : s(std::move(from)) {}
  Secret(const Secret&) = delete;
  Secret& operator=(const Secret&) = delete;
  ~Secret() { Wipe(); }
  void Wipe() { OPENSSL_cleanse(s.data(), s.size()); }
  const uint8_t* data() const { return reinterpret_cast<const uint8_t*>(s.data()); }
};

const uint8_t* Of(const std::string& s) { return reinterpret_cast<const uint8_t*>(s.data()); }
uint8_t* Of(std::string* s) { return reinterpret_cast<uint8_t*>(s->data()); }

std::string Sum(const std::string& s) {
  std::string sum(SHA256_DIGEST_LENGTH, 0);
  SHA256(Of(s), s.size(), Of(&sum));
  return sum;
}

std::string From(CBB* cbb) {
  std::string s(reinterpret_cast<const char*>(CBB_data(cbb)), CBB_len(cbb));
  OPENSSL_cleanse(const_cast<uint8_t*>(CBB_data(cbb)), CBB_len(cbb));
  return s;
}

// ---------------------------------------------------------------- what a key may do
struct Rules {
  std::vector<std::pair<uint32_t, std::string>> all;  // a number is eight bytes of it, and "yes" is none

  bool Read(In* in) {
    for (uint32_t n = in->Number(); in->good && n > 0; n--) {
      const uint32_t tag = in->Number();
      all.emplace_back(tag, in->Bytes());
      const uint32_t kind = tag >> 28;
      if (kind != 7 && kind != 8 && kind != 9 && all.back().second.size() != 8) in->good = false;
    }
    return in->good;
  }
  void Write(Out* out) const {
    out->Number(static_cast<uint32_t>(all.size()));
    for (const auto& [tag, value] : all) {
      out->Number(tag);
      out->Bytes(value);
    }
  }
  static int64_t Number(const std::string& value) {
    int64_t n = 0;
    memcpy(&n, value.data(), std::min<size_t>(8, value.size()));
    return n;
  }
  const std::string* Find(uint32_t tag) const {
    for (const auto& one : all) if (one.first == tag) return &one.second;
    return nullptr;
  }
  int64_t Get(uint32_t tag, int64_t otherwise) const {
    const std::string* found = Find(tag);
    return found ? Number(*found) : otherwise;
  }
  bool Has(uint32_t tag, int64_t value) const {
    return std::any_of(all.begin(), all.end(), [&](const auto& one) { return one.first == tag && Number(one.second) == value; });
  }
  void Add(uint32_t tag, int64_t value) { all.emplace_back(tag, std::string(reinterpret_cast<const char*>(&value), 8)); }
};

int64_t Now() {
  FILETIME t;
  GetSystemTimePreciseAsFileTime(&t);
  return static_cast<int64_t>((static_cast<uint64_t>(t.dwHighDateTime) << 32 | t.dwLowDateTime) / 10'000) - 11'644'473'600'000;
}

int Bits(int64_t digest) {
  static constexpr int kBits[] = {0, 128, 160, 224, 256, 384, 512};
  return digest > 0 && digest <= kSha512 ? kBits[digest] : 0;
}

const EVP_MD* Digest(int64_t digest) {
  switch (digest) {
    case kMd5: return EVP_md5();
    case kSha1: return EVP_sha1();
    case kSha224: return EVP_sha224();
    case kSha256: return EVP_sha256();
    case kSha384: return EVP_sha384();
    case kSha512: return EVP_sha512();
  }
  return nullptr;
}

Said LeastMac(const Rules& wanted, int64_t from, int64_t to) {
  if (!wanted.Find(kLeastMac)) return kMissingLeastMac;
  const int64_t bits = wanted.Get(kLeastMac, 0);
  return bits % 8 == 0 && bits >= from && bits <= to ? kGood : kUnsupportedLeastMac;
}

// Whether there can be such a key.
Said MayMake(const Rules& wanted, bool imported) {
  const int64_t size = wanted.Get(kKeySize, 0);
  const bool sized = size != 0 || !imported;  // (an imported one has the size that it has)
  switch (wanted.Get(kAlgorithm, -1)) {
    case kRsa:
      return !sized || size == 512 || size == 768 || size == 1024 || size == 2048 || size == 3072 || size == 4096 ? kGood : kUnsupportedSize;
    case kEc: {
      const int64_t curve = wanted.Get(kCurve, kP256);
      return curve >= kP224 && curve <= k25519 ? kGood : kUnsupportedSize;
    }
    case kAes:
      if (sized && size != 128 && size != 192 && size != 256) return kUnsupportedSize;
      return wanted.Has(kBlockMode, kGcm) ? LeastMac(wanted, 96, 128) : kGood;
    case kTripleDes:
      return !sized || size == 168 ? kGood : kUnsupportedSize;
    case kHmac:
      if (sized && (size % 8 || size < 64 || size > 1024)) return kUnsupportedSize;
      return Digest(wanted.Get(kDigest, kNoDigest)) ? LeastMac(wanted, 64, 512) : kUnsupportedDigest;
  }
  return kUnsupportedAlgorithm;
}

// One of the values that the key was made for.
Said Among(const Rules& key, const Rules& wanted, uint32_t tag, Said none, Said other, int64_t* value) {
  if (!wanted.Find(tag)) return none;
  *value = wanted.Get(tag, 0);
  return key.Has(tag, *value) ? kGood : other;
}

// How much of a sum there will be: less of it is easier to guess, so the key says how little is enough.
Said MacLength(const Rules& key, const Rules& wanted, int64_t most) {
  if (!wanted.Find(kMacLength)) return kMissingMac;
  const int64_t bits = wanted.Get(kMacLength, 0);
  if (bits <= 0 || bits % 8 || bits > most) return kUnsupportedMac;
  if (!key.Find(kLeastMac)) return kMissingLeastMac;
  return bits >= key.Get(kLeastMac, 0) ? kGood : kInvalidMac;
}

Said MayUseRsa(const Rules& key, const Rules& wanted, bool sign) {
  int64_t padding = 0, digest = 0;
  if (const Said s = Among(key, wanted, kPadding, kUnsupportedPadding, kIncompatiblePadding, &padding)) return s;
  if (sign) {
    if (padding != kNoPadding && padding != kPss && padding != kPkcs1Sign) return kUnsupportedPadding;
    if (const Said s = Among(key, wanted, kDigest, kUnsupportedDigest, kIncompatibleDigest, &digest)) return s;
    if (padding == kNoPadding && digest != kNoDigest) return kIncompatibleDigest;
    if (padding == kPss && (!Bits(digest) || key.Get(kKeySize, 0) < 2 * Bits(digest) + 9)) return kIncompatibleDigest;
    return kGood;
  }
  if (padding != kNoPadding && padding != kOaep && padding != kPkcs1Encrypt) return kUnsupportedPadding;
  if (padding != kOaep) return kGood;
  if (const Said s = Among(key, wanted, kDigest, kUnsupportedDigest, kIncompatibleDigest, &digest)) return s;
  if (!Bits(digest)) return kIncompatibleDigest;
  // The digest of the mask is SHA-1 if nobody says anything.  (Keys of older versions of Android say nothing of it.)
  const int64_t mask = wanted.Get(kMaskDigest, kSha1);
  if (!Digest(mask)) return kUnsupportedMask;
  return (!wanted.Find(kMaskDigest) && !key.Find(kMaskDigest)) || key.Has(kMaskDigest, mask) ? kGood : kIncompatibleMask;
}

Said MayUseBlocks(const Rules& key, const Rules& wanted, bool aes) {
  int64_t mode = 0, padding = 0;
  if (!wanted.Find(kBlockMode)) return kUnsupportedMode;
  mode = wanted.Get(kBlockMode, 0);
  if (mode != kEcb && mode != kCbc && !(aes && (mode == kGcm || mode == kCtr))) return kUnsupportedMode;
  if (!key.Has(kBlockMode, mode)) return kIncompatibleMode;
  if (const Said s = Among(key, wanted, kPadding, kUnsupportedPadding, kIncompatiblePadding, &padding)) return s;
  if (padding != kNoPadding && !(padding == kPkcs7 && (mode == kCbc || mode == kEcb))) return kIncompatiblePadding;
  if (mode == kGcm) {
    if (const Said s = MacLength(key, wanted, 128)) return s;
  }
  const std::string* nonce = wanted.Find(kNonce);
  if (nonce && (mode == kEcb || nonce->size() != (mode == kGcm ? 12u : aes ? 16u : 8u))) return kInvalidNonce;
  return kGood;
}

// Whether the key does this now, whoever asks.
Said MayUse(const Rules& key, const Rules& wanted) {
  if (!wanted.Find(kPurpose)) return kUnsupportedPurpose;
  const int64_t purpose = wanted.Get(kPurpose, -1), algorithm = key.Get(kAlgorithm, -1);
  const bool makes = purpose == kEncrypt || purpose == kSign, ciphers = purpose == kEncrypt || purpose == kDecrypt;
  // (What needs only the public part of a pair, the app does by itself.)
  if (!(algorithm == kRsa ? purpose == kSign || purpose == kDecrypt : algorithm == kEc ? purpose == kSign || purpose == kAgree
        : algorithm == kHmac ? purpose == kSign : ciphers)) return kUnsupportedPurpose;
  if (!key.Has(kPurpose, purpose)) return kIncompatiblePurpose;
  const int64_t now = Now();
  if (key.Get(kActiveFrom, 0) > now) return kNotYet;
  if (makes && key.Get(kMakesUntil, INT64_MAX) < now) return kExpired;
  if (purpose == kDecrypt && key.Get(kOpensUntil, INT64_MAX) < now) return kExpired;
  if (makes && wanted.Find(kNonce) && !key.Find(kCallerNonce)) return kNonceProhibited;
  int64_t digest = 0;
  switch (algorithm) {
    case kRsa: return MayUseRsa(key, wanted, purpose == kSign);
    case kAes:
    case kTripleDes: return MayUseBlocks(key, wanted, algorithm == kAes);
    case kEc:
      if (purpose == kAgree) return kGood;
      if (const Said s = Among(key, wanted, kDigest, kUnsupportedDigest, kIncompatibleDigest, &digest)) return s;
      return digest == kMd5 || (key.Get(kCurve, -1) == k25519 && digest != kNoDigest) ? kUnsupportedDigest : kGood;
    case kHmac:
      if (const Said s = Among(key, wanted, kDigest, kUnsupportedDigest, kIncompatibleDigest, &digest)) return s;
      return Digest(digest) ? MacLength(key, wanted, Bits(digest)) : kIncompatibleDigest;
  }
  return kUnsupportedAlgorithm;
}

// ---------------------------------------------------------------- the files
struct Key {
  uint64_t id = 0;
  std::string alias, certificate, chain;
  int64_t when = 0;
  uint32_t left = 0;   // how often it may still be used, if the rules say how often
  Rules rules;
  std::string closed;  // the secret and the sum of the rules, as Windows closed them; nothing if there is only a certificate
};

// A file: kMagic, the form, 1 (Windows closed it), how long the rest is; the rest; and the SHA-256 of all that.
// (The numbers of the head are written with the highest byte first, as those of older forms, which Java wrote.)
constexpr uint32_t kMagic = 0x4B455953, kForm = 3;
constexpr size_t kHead = 16, kSum = SHA256_DIGEST_LENGTH;
constexpr wchar_t kPart[] = L".part", kDamaged[] = L".damaged";
enum class State { kWhole, kDamaged, kOlder, kNewer, kGone, kUnread };

struct Names {  // what a folder has
  bool unread = false;
  std::vector<std::pair<std::string, uint64_t>> all;
  std::map<uint64_t, int64_t> when;
  std::vector<std::pair<std::string, uint64_t>> replaced;  // a later one has their name, and they were not deleted yet
  std::map<std::string, uint64_t> damaged;  // that still say whose they were
  std::vector<uint64_t> older;
};

SRWLOCK g_lock = SRWLOCK_INIT;
struct Seen {
  State state;
  std::string alias;
  int64_t when;
};
std::map<std::string, std::map<uint64_t, Seen>> g_seen;  // by app; a file keeps its name and its time as long as it is there
// What NamesOf said last.  It holds until a keeper changed something, in whichever process (Changes), or until Windows says
// that a file came or went: that hears of others, too, but nobody promises that it hears in time.
struct Listed {
  HANDLE changes = nullptr;  // null: nobody would say it, and the folder is read each time
  std::shared_ptr<const Names> names;
  LONG64 count = 0;  // the changes there had been before the folder was read
};
std::map<std::string, Listed> g_listed;

// Windows takes back what a thread asked to be told of a folder when that thread ends, and that looks as if something had
// changed.  Each question of a box has a thread of its own (box.cc), so one that stays asks for all of them.
struct Staying {
  HANDLE wanted, done;
  const std::function<void()>* what;
};
void OnStayingThread(const std::function<void()>& what) {  // (g_lock is held: one at a time)
  static Staying* const staying = [] {
    auto* s = new Staying{CreateEventW(nullptr, FALSE, FALSE, nullptr), CreateEventW(nullptr, FALSE, FALSE, nullptr), nullptr};
    const HANDLE thread = !s->wanted || !s->done ? nullptr : CreateThread(nullptr, 1 << 16, [](void* data) -> DWORD {
      auto* its = static_cast<Staying*>(data);
      while (WaitForSingleObject(its->wanted, INFINITE) == WAIT_OBJECT_0) {
        (*its->what)();
        SetEvent(its->done);
      }
      return 1;
    }, s, 0, nullptr);
    if (!thread) Die("no thread for the keys: error %lu", GetLastError());
    CloseHandle(thread);
    return s;
  }();
  staying->what = &what;
  SetEvent(staying->wanted);
  WaitForSingleObject(staying->done, INFINITE);
}

std::wstring Hex(uint64_t id) {
  wchar_t text[20];
  swprintf(text, 20, L"%llx", static_cast<unsigned long long>(id));
  return text;
}
std::wstring FolderOf(const std::string& app) { return PlaceOf("/data/system/keys/" + app); }
std::wstring FileOf(const std::string& app, uint64_t id) { return FolderOf(app) + L"\\" + Hex(id); }

// What the processes that keep the keys of an app share has this name.
std::wstring SharedName(const std::string& app) {
  const std::wstring folder = FolderOf(app);
  const std::string sum = Sum(std::string(reinterpret_cast<const char*>(folder.data()), folder.size() * sizeof(wchar_t)));
  std::wstring name = L"Local\\AndroidEngineKeys.";
  for (int i = 0; i < 12; i++) name += L"0123456789abcdef"[static_cast<uint8_t>(sum[i]) & 15];
  return name;
}

// How often the files of an app were changed, for all processes at once.  It begins anew when the last one ends, and then
// nobody remembers a list either.  Null: there is no such memory, and no list may be remembered.
volatile LONG64* Changes(const std::string& app) {
  static SRWLOCK lock = SRWLOCK_INIT;
  static std::map<std::string, volatile LONG64*> all;
  Lock held(&lock);
  volatile LONG64*& count = all[app];
  if (!count) {
    const HANDLE memory = CreateFileMappingW(INVALID_HANDLE_VALUE, nullptr, PAGE_READWRITE, 0, sizeof(LONG64), (SharedName(app) + L".changes").c_str());
    if (memory) count = static_cast<volatile LONG64*>(MapViewOfFile(memory, FILE_MAP_READ | FILE_MAP_WRITE, 0, 0, sizeof(LONG64)));
    if (!count) Log("the changes of the keys of %s are not counted: error %lu", app.c_str(), GetLastError());
    // (The handle stays open: without one the memory has no name, and another process would count for itself.)
    if (memory && !count) CloseHandle(memory);
  }
  return count;
}
// After each change, and before the Turn is over.
void Changed(const std::string& app) {
  if (volatile LONG64* const count = Changes(app)) InterlockedIncrement64(count);
}

// One process changes the keys of an app at a time.
class Turn {
 public:
  explicit Turn(const std::string& app) {
    const std::wstring name = SharedName(app);
    mutex_ = CreateMutexW(nullptr, FALSE, name.c_str());
    const DWORD said = mutex_ ? WaitForSingleObject(mutex_, 20'000) : WAIT_FAILED;
    mine_ = said == WAIT_OBJECT_0 || said == WAIT_ABANDONED;
    if (said == WAIT_ABANDONED) Changed(app);  // (one was ended after it changed something, maybe before it said so)
    if (!mine_) Log("the keys of %s are held by another: %lu, error %lu", app.c_str(), said, GetLastError());
  }
  ~Turn() {
    if (mine_) ReleaseMutex(mutex_);
    if (mutex_) CloseHandle(mutex_);
  }
  Turn(const Turn&) = delete;
  explicit operator bool() const { return mine_; }

 private:
  HANDLE mutex_;
  bool mine_;
};

uint32_t Highest(uint32_t n) { return __builtin_bswap32(n); }

bool ReadWhole(const std::wstring& place, std::string* all, bool* gone) {
  HANDLE h;
  for (int i = 0;; i++) {
    h = CreateFileW(place.c_str(), GENERIC_READ, FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE, nullptr, OPEN_EXISTING, 0, nullptr);
    // (Another one just takes its place.)
    if (h != INVALID_HANDLE_VALUE || i == 20 || (GetLastError() != ERROR_ACCESS_DENIED && GetLastError() != ERROR_SHARING_VIOLATION)) break;
    Sleep(25);
  }
  *gone = h == INVALID_HANDLE_VALUE && (GetLastError() == ERROR_FILE_NOT_FOUND || GetLastError() == ERROR_PATH_NOT_FOUND);
  if (h == INVALID_HANDLE_VALUE) {
    if (!*gone) Log("%ls was not opened: error %lu", place.c_str(), GetLastError());
    return false;
  }
  LARGE_INTEGER size;
  bool good = GetFileSizeEx(h, &size) && size.QuadPart < 1 << 24;
  DWORD n = 0;
  if (good) all->resize(static_cast<size_t>(size.QuadPart));
  good = good && ReadFile(h, all->data(), static_cast<DWORD>(all->size()), &n, nullptr) && n == all->size();
  if (!good) Log("%ls was not read: %lu of %lld bytes, error %lu", place.c_str(), n, size.QuadPart, GetLastError());
  CloseHandle(h);
  return good;
}

State Load(const std::string& app, uint64_t id, Key* key) {
  std::string all;
  bool gone;
  if (!ReadWhole(FileOf(app, id), &all, &gone)) return gone ? State::kGone : State::kUnread;
  uint32_t head[4];
  if (all.size() < 4) return State::kOlder;  // (Java knows what to do with what the first form left)
  memcpy(head, all.data(), std::min(all.size(), sizeof head));
  if (Highest(head[0]) != kMagic) return State::kOlder;
  if (all.size() < kHead) return State::kDamaged;
  if (Highest(head[1]) < kForm) return State::kOlder;
  if (Highest(head[1]) > kForm) return State::kNewer;
  In in{all, kHead};
  key->id = id;
  key->alias = in.Bytes();
  const size_t length = Highest(head[3]);
  if (!in.good) key->alias.clear();
  if (length != all.size() - kHead - kSum || all.size() < kHead + kSum) return State::kDamaged;
  if (Sum(all.substr(0, kHead + length)) != all.substr(kHead + length)) return State::kDamaged;
  key->when = static_cast<int64_t>(in.Long());
  key->left = in.Number();
  key->certificate = in.Bytes();
  key->chain = in.Bytes();
  if (!key->rules.Read(&in)) return State::kDamaged;
  key->closed = in.Bytes();
  return in.good ? State::kWhole : State::kDamaged;
}

Said Write(const std::string& app, uint64_t id, const std::string& all);

Said Save(const std::string& app, const Key& key) {
  Out rest;
  rest.Bytes(key.alias);
  rest.Long(static_cast<uint64_t>(key.when));
  rest.Number(key.left);
  rest.Bytes(key.certificate);
  rest.Bytes(key.chain);
  key.rules.Write(&rest);
  rest.Bytes(key.closed);
  Out all;
  for (const uint32_t n : {kMagic, kForm, 1u, static_cast<uint32_t>(rest.all.size())}) all.Number(Highest(n));
  all.all += rest.all;
  all.all += Sum(all.all);
  return Write(app, key.id, all.all);
}

Said Write(const std::string& app, uint64_t id, const std::string& all) {
  const std::wstring place = FileOf(app, id), part = place + kPart;
  CreateDirectoryW(PlaceOf("/data/system/keys").c_str(), nullptr);
  CreateDirectoryW(FolderOf(app).c_str(), nullptr);
  const HANDLE h = CreateFileW(part.c_str(), GENERIC_WRITE, 0, nullptr, CREATE_ALWAYS, 0, nullptr);
  DWORD n = 0;
  // (On the disk before the old one goes: else the name may be there after a power cut, and nothing in the file.)
  bool good = h != INVALID_HANDLE_VALUE && WriteFile(h, all.data(), static_cast<DWORD>(all.size()), &n, nullptr) &&
              n == all.size() && FlushFileBuffers(h);
  if (h != INVALID_HANDLE_VALUE) CloseHandle(h);
  for (int i = 0; good; i++) {
    if (MoveFileExW(part.c_str(), place.c_str(), MOVEFILE_REPLACE_EXISTING | MOVEFILE_WRITE_THROUGH)) {
      Changed(app);
      return kGood;
    }
    if (i == 20) break;
    Sleep(25);  // (somebody reads the old one)
  }
  Log("a key of %s was not saved: error %lu", app.c_str(), GetLastError());
  DeleteFileW(part.c_str());
  return kSystemError;
}

bool Delete(const std::string& app, uint64_t id) {
  if (DeleteFileW(FileOf(app, id).c_str()) || GetLastError() == ERROR_FILE_NOT_FOUND || GetLastError() == ERROR_PATH_NOT_FOUND) {
    Changed(app);
    return true;
  }
  Log("a key of %s was not deleted: error %lu", app.c_str(), GetLastError());
  return false;
}

void PutAside(const std::string& app, uint64_t id) {
  const std::wstring place = FileOf(app, id);
  if (!MoveFileExW(place.c_str(), (place + kDamaged).c_str(), MOVEFILE_REPLACE_EXISTING)) Log("a damaged key of %s cannot be put aside: error %lu", app.c_str(), GetLastError());
  Changed(app);
}

// The keys of an app.  Another process of it may change them at any time, so it is looked each time whether one did.  In a
// Turn nobody does, and this is what is there.
std::shared_ptr<const Names> NamesOf(const std::string& app) {
  const std::wstring folder = FolderOf(app);
  Lock lock(&g_lock);
  Listed& listed = g_listed[app];
  volatile LONG64* const changes = Changes(app);
  const LONG64 count = changes ? InterlockedCompareExchange64(changes, 0, 0) : 0;  // (before the folder is read)
  if (!changes || count != listed.count) listed.names = nullptr;
  if (listed.changes && WaitForSingleObject(listed.changes, 0) != WAIT_TIMEOUT) {
    listed.names = nullptr;
    // (Asked for before the folder is read: what changes meanwhile is heard the next time.)
    OnStayingThread([&] {
      if (FindNextChangeNotification(listed.changes)) return;
      FindCloseChangeNotification(listed.changes);
      listed.changes = nullptr;
    });
  }
  if (listed.names) return listed.names;
  if (!listed.changes) {
    OnStayingThread([&] { listed.changes = FindFirstChangeNotificationW(folder.c_str(), FALSE, FILE_NOTIFY_CHANGE_FILE_NAME); });
    if (listed.changes == INVALID_HANDLE_VALUE) listed.changes = nullptr;  // (no key yet)
  }
  std::map<uint64_t, Seen>& seen = g_seen[app];
  const auto made = std::make_shared<Names>();
  Names& names = *made;
  std::map<std::string, std::pair<int64_t, uint64_t>> newest;
  WIN32_FIND_DATAW data;
  const HANDLE find = FindFirstFileW((folder + L"\\*").c_str(), &data);
  if (find == INVALID_HANDLE_VALUE && GetLastError() != ERROR_FILE_NOT_FOUND && GetLastError() != ERROR_PATH_NOT_FOUND) {
    Log("the keys of %s were not listed: error %lu", app.c_str(), GetLastError());
    names.unread = true;
  }
  std::vector<uint64_t> ids;
  if (find != INVALID_HANDLE_VALUE) {
    do {
      const std::wstring name = data.cFileName;
      if (!name.empty() && name.size() <= 16 && name.find_first_not_of(L"0123456789abcdef") == std::wstring::npos) ids.push_back(wcstoull(name.c_str(), nullptr, 16));
      // (Of a process that was ended while it wrote.  Another one may be writing now.)
      const size_t end = name.size() - std::min(name.size(), wcslen(kPart));
      FILETIME now;
      GetSystemTimeAsFileTime(&now);
      const auto number = [](const FILETIME& t) { return static_cast<int64_t>(static_cast<uint64_t>(t.dwHighDateTime) << 32 | t.dwLowDateTime); };
      if ((name.substr(end) == kPart || (name.size() > 4 && name.substr(name.size() - 4) == L".new")) && number(now) - number(data.ftLastWriteTime) > 600'000'000) {
        DeleteFileW((folder + L"\\" + name).c_str());
      }
    } while (FindNextFileW(find, &data));
    if (GetLastError() != ERROR_NO_MORE_FILES) {
      Log("the keys of %s were not listed to the end: error %lu", app.c_str(), GetLastError());
      names.unread = true;
    }
    FindClose(find);
  }
  std::map<uint64_t, Seen> before;
  before.swap(seen);
  for (const uint64_t id : ids) {
    Key key;
    State state;
    if (const auto was = before.find(id); was != before.end()) {
      state = was->second.state;
      key.alias = was->second.alias;
      key.when = was->second.when;
    } else {
      state = Load(app, id, &key);
    }
    if (state == State::kWhole || state == State::kDamaged) seen[id] = {state, key.alias, key.when};
    switch (state) {
      case State::kWhole: {
        // Two of one name: another process just makes it anew, or was ended after the new one was there and before the
        // old one was away.  (Who only looks deletes nothing: two that delete one file at once hinder each other.)
        const auto [other, first] = newest.try_emplace(key.alias, key.when, id);
        if (first) break;
        const uint64_t old = other->second.first <= key.when ? other->second.second : id;
        if (old != id) other->second = {key.when, id};
        names.replaced.emplace_back(key.alias, old);
        break;
      }
      case State::kDamaged:
        Log("the key %ls of %s is damaged", Hex(id).c_str(), app.c_str());
        if (key.alias.empty()) PutAside(app, id);
        else names.damaged[key.alias] = id;
        break;
      case State::kOlder:
        names.older.push_back(id);
        break;
      case State::kNewer:
      case State::kUnread:
        Log("the key %ls of %s was not read", Hex(id).c_str(), app.c_str());
        names.unread = true;
        break;
      case State::kGone:
        break;
    }
  }
  for (const auto& [alias, one] : newest) {
    names.all.emplace_back(alias, one.second);
    names.when[one.second] = one.first;
  }
  if (changes && listed.changes && !names.unread) {
    listed.names = made;
    listed.count = count;
  }
  return made;
}

// The file is not what it was when it was seen first.
void Forget(const std::string& app, uint64_t id) {
  Lock lock(&g_lock);
  g_seen[app].erase(id);
  g_listed[app].names = nullptr;
}

std::string Owner(const std::string& app) { return "android-windows-engine: kept for " + app; }

Said Close(const std::string& app, const Secret& secret, Key* key) {
  Out rules, inner;
  key->rules.Write(&rules);
  inner.Bytes(Sum(rules.all));
  inner.Bytes(secret.s);
  const Secret all(std::move(inner.all));
  return SealFor(true, Owner(app), all.s, &key->closed) == 0 ? kGood : kSystemError;
}

Said Open(const std::string& app, const Key& key, Secret* secret) {
  Secret all;
  const int64_t done = SealFor(false, Owner(app), key.closed, &all.s);
  // (As when the lock of a phone was taken away: the app has to make a new key.)
  if (done != 0) return done == -kEPERM ? kInvalidated : kSystemError;
  Out rules;
  key.rules.Write(&rules);
  In in{all.s};
  const std::string sum = in.Bytes();
  secret->s = in.Bytes();
  return in.good && sum == Sum(rules.all) ? kGood : kCorrupted;
}

// ---------------------------------------------------------------- finding, making and deleting
struct Which {
  bool by_id;
  uint64_t id;
  std::string alias;
  explicit Which(In* in) : by_id(in->Number() != 0), id(in->Long()), alias(in->Bytes()) {}
};

// (In a Turn.)
bool DeleteReplaced(const std::string& app, const std::string& name) {
  const std::shared_ptr<const Names> list = NamesOf(app);
  bool good = true;
  for (const auto& [alias, old] : list->replaced) if (alias == name) good = Delete(app, old) && good;
  return good;
}

Said Find(const std::string& app, const Which& which, Key* key) {
  std::unique_ptr<Turn> alone;
  for (int again = 0; again < 4; again++) {
    const std::shared_ptr<const Names> list = NamesOf(app);
    const Names& names = *list;
    if (!names.older.empty()) return kOlder;
    const auto found = std::find_if(names.all.begin(), names.all.end(), [&](const auto& one) { return which.by_id ? one.second == which.id : one.first == which.alias; });
    if (found == names.all.end()) {
      if (!which.by_id && names.damaged.count(which.alias)) return kCorrupted;
      // (An app that hears "not found" makes a new key, and then the old one is lost.  So it is said only when nobody
      // changes the folder at the same time.)
      if (names.unread) return kSystemError;
      if (alone) return *alone ? kNotFound : kSystemError;
      alone = std::make_unique<Turn>(app);
      continue;
    }
    *key = Key();
    const State how = Load(app, found->second, key);
    if (how == State::kWhole) return kGood;
    if (how == State::kDamaged) Forget(app, found->second);
    if (how != State::kGone) return how == State::kDamaged ? kCorrupted : kSystemError;
    // It was deleted, or another took its place, just now.  Nobody does that in a Turn.
    if (!alone) alone = std::make_unique<Turn>(app);
    if (!*alone) return kSystemError;
  }
  Log("a key of %s is in the list each time, and its file is not there", app.c_str());
  return kSystemError;
}

// Takes the place of whatever has this name.  It is always later than that one, also within one millisecond and when
// the clock was set back: whoever sees both for a moment (NamesOf) keeps the later one.
Said Put(const std::string& app, Key* key) {
  const std::shared_ptr<const Names> list = NamesOf(app);
  const Names& names = *list;
  uint64_t id;
  RAND_bytes(reinterpret_cast<uint8_t*>(&id), sizeof id);
  key->id = id >> 1;
  key->when = Now();
  for (const auto& [alias, old] : names.all) if (alias == key->alias) key->when = std::max(key->when, names.when.at(old) + 1);
  if (const Said s = Save(app, *key)) return s;
  for (const auto& [alias, old] : names.replaced) if (alias == key->alias && !Delete(app, old)) return kSystemError;
  for (const auto& [alias, old] : names.all) if (alias == key->alias && !Delete(app, old)) return kSystemError;
  if (const auto bad = names.damaged.find(key->alias); bad != names.damaged.end()) PutAside(app, bad->second);
  return kGood;
}

void Tell(const Key& key, Out* out) {
  out->Long(key.id);
  out->Long(static_cast<uint64_t>(key.when));
  out->Bytes(key.certificate);
  out->Bytes(key.chain);
  Rules rules = key.rules;
  for (auto& [tag, value] : rules.all) if (tag == kUses) memcpy(value.data(), &key.left, sizeof key.left);
  rules.Write(out);
  out->Number(!key.closed.empty());
}

// ---------------------------------------------------------------- new keys
constexpr uint8_t kOidRsaSha256[] = {0x2a, 0x86, 0x48, 0x86, 0xf7, 0x0d, 0x01, 0x01, 0x0b};
constexpr uint8_t kOidEcSha256[] = {0x2a, 0x86, 0x48, 0xce, 0x3d, 0x04, 0x03, 0x02};
constexpr uint8_t kOidEd25519[] = {0x2b, 0x65, 0x70};
constexpr uint8_t kOidName[] = {0x55, 0x04, 0x03};

bool AddWay(CBB* to, int kind) {
  CBB way, oid, none;
  if (!CBB_add_asn1(to, &way, CBS_ASN1_SEQUENCE) || !CBB_add_asn1(&way, &oid, CBS_ASN1_OBJECT)) return false;
  if (kind == EVP_PKEY_RSA) return CBB_add_bytes(&oid, kOidRsaSha256, sizeof kOidRsaSha256) && CBB_add_asn1(&way, &none, CBS_ASN1_NULL) && CBB_flush(to);
  if (kind == EVP_PKEY_EC) return CBB_add_bytes(&oid, kOidEcSha256, sizeof kOidEcSha256) && CBB_flush(to);
  return CBB_add_bytes(&oid, kOidEd25519, sizeof kOidEd25519) && CBB_flush(to);
}

bool AddTime(CBB* to, int64_t millis) {
  // (Android's end of all keys is in 2048, and that of other apps may be later than a certificate can say.)
  const int64_t seconds = std::clamp<int64_t>(millis >= 0 ? millis / 1000 : (millis - 999) / 1000, 0, 253402300799);
  tm t = {};
  const __time64_t when = seconds;
  if (_gmtime64_s(&t, &when) != 0) return false;
  const int year = t.tm_year + 1900;
  const bool brief = year < 2050;
  char text[24];
  const int n = brief ? snprintf(text, sizeof text, "%02d%02d%02d%02d%02d%02dZ", year % 100, t.tm_mon + 1, t.tm_mday, t.tm_hour, t.tm_min, t.tm_sec)
                      : snprintf(text, sizeof text, "%04d%02d%02d%02d%02d%02dZ", year, t.tm_mon + 1, t.tm_mday, t.tm_hour, t.tm_min, t.tm_sec);
  CBB time;
  return CBB_add_asn1(to, &time, brief ? CBS_ASN1_UTCTIME : CBS_ASN1_GENERALIZEDTIME) && CBB_add_bytes(&time, reinterpret_cast<const uint8_t*>(text), n) && CBB_flush(to);
}

// What Android wants to have the public key in.  The key signs it itself, so it proves nothing.
bool Certificate(EVP_PKEY* pair, const Rules& wanted, std::string* out) {
  const int kind = EVP_PKEY_id(pair);
  bssl::ScopedCBB body, all, open;
  CBB parts, version, serial, dates, name, set, one, oid, text;
  std::string number = wanted.Find(kSerial) && !wanted.Find(kSerial)->empty() ? *wanted.Find(kSerial) : std::string("\x01");
  while (number.size() > 1 && ((number[0] == 0 && !(number[1] & 0x80)) || (number[0] == '\xff' && (number[1] & 0x80)))) number.erase(0, 1);
  if (!CBB_init(open.get(), 512) || !EVP_marshal_public_key(open.get(), pair)) return false;
  std::string whose = wanted.Find(kSubject) ? *wanted.Find(kSubject) : "";
  if (whose.empty()) {
    static constexpr char kWhose[] = "Android Keystore Key";
    bssl::ScopedCBB n;
    if (!CBB_init(n.get(), 64) || !CBB_add_asn1(n.get(), &name, CBS_ASN1_SEQUENCE) || !CBB_add_asn1(&name, &set, CBS_ASN1_SET) ||
        !CBB_add_asn1(&set, &one, CBS_ASN1_SEQUENCE) || !CBB_add_asn1(&one, &oid, CBS_ASN1_OBJECT) || !CBB_add_bytes(&oid, kOidName, sizeof kOidName) ||
        !CBB_add_asn1(&one, &text, CBS_ASN1_UTF8STRING) || !CBB_add_bytes(&text, reinterpret_cast<const uint8_t*>(kWhose), sizeof kWhose - 1) || !CBB_flush(n.get())) return false;
    whose = From(n.get());
  }
  if (!CBB_init(body.get(), 1024) || !CBB_add_asn1(body.get(), &parts, CBS_ASN1_SEQUENCE) ||
      !CBB_add_asn1(&parts, &version, CBS_ASN1_CONTEXT_SPECIFIC | CBS_ASN1_CONSTRUCTED | 0) || !CBB_add_asn1_uint64(&version, 2) ||
      !CBB_add_asn1(&parts, &serial, CBS_ASN1_INTEGER) || !CBB_add_bytes(&serial, Of(number), number.size()) || !AddWay(&parts, kind) ||
      !CBB_add_bytes(&parts, Of(whose), whose.size()) || !CBB_add_asn1(&parts, &dates, CBS_ASN1_SEQUENCE) ||
      !AddTime(&dates, wanted.Get(kNotBefore, 0)) || !AddTime(&dates, wanted.Get(kNotAfter, 2461449600000)) || !CBB_flush(&parts) ||
      !CBB_add_bytes(&parts, Of(whose), whose.size()) || !CBB_add_bytes(&parts, CBB_data(open.get()), CBB_len(open.get())) || !CBB_flush(body.get())) return false;
  const std::string said = From(body.get());
  std::string signature(64, 0);  // a key that cannot sign leaves this empty
  if (kind != EVP_PKEY_X25519) {
    bssl::ScopedEVP_MD_CTX sign;
    size_t size = 0;
    if (!EVP_DigestSignInit(sign.get(), nullptr, kind == EVP_PKEY_ED25519 ? nullptr : EVP_sha256(), nullptr, pair) ||
        !EVP_DigestSign(sign.get(), nullptr, &size, Of(said), said.size())) return false;
    signature.resize(size);
    if (!EVP_DigestSign(sign.get(), Of(&signature), &size, Of(said), said.size())) return false;
    signature.resize(size);
  }
  CBB whole, bits;
  if (!CBB_init(all.get(), 1024) || !CBB_add_asn1(all.get(), &whole, CBS_ASN1_SEQUENCE) || !CBB_add_bytes(&whole, Of(said), said.size()) || !AddWay(&whole, kind) ||
      !CBB_add_asn1(&whole, &bits, CBS_ASN1_BITSTRING) || !CBB_add_u8(&bits, 0) || !CBB_add_bytes(&bits, Of(signature), signature.size()) || !CBB_flush(all.get())) return false;
  *out = From(all.get());
  return true;
}

bssl::UniquePtr<EVP_PKEY> Pair(const Secret& secret) {
  CBS cbs;
  CBS_init(&cbs, secret.data(), secret.s.size());
  return bssl::UniquePtr<EVP_PKEY>(EVP_parse_private_key(&cbs));
}

int CurveOf(EVP_PKEY* pair) {
  if (EVP_PKEY_id(pair) == EVP_PKEY_ED25519 || EVP_PKEY_id(pair) == EVP_PKEY_X25519) return k25519;
  const EC_KEY* ec = EVP_PKEY_get0_EC_KEY(pair);
  switch (ec ? EC_GROUP_get_curve_name(EC_KEY_get0_group(ec)) : 0) {
    case NID_secp224r1: return kP224;
    case NID_X9_62_prime256v1: return kP256;
    case NID_secp384r1: return kP384;
    case NID_secp521r1: return kP521;
  }
  return -1;
}

Said NewPair(const Rules& wanted, bssl::UniquePtr<EVP_PKEY>* pair) {
  const int64_t size = wanted.Get(kKeySize, 0);
  pair->reset(EVP_PKEY_new());
  if (wanted.Get(kAlgorithm, 0) == kRsa) {
    bssl::UniquePtr<RSA> rsa(RSA_new());
    bssl::UniquePtr<BIGNUM> e(BN_new());
    if (!BN_set_u64(e.get(), static_cast<uint64_t>(wanted.Get(kExponent, 65537)))) return kUnknown;
    return RSA_generate_key_ex(rsa.get(), static_cast<int>(size), e.get(), nullptr) && EVP_PKEY_set1_RSA(pair->get(), rsa.get()) ? kGood : kInvalidArgument;
  }
  const int64_t curve = wanted.Get(kCurve, size == 224 ? kP224 : size == 384 ? kP384 : size == 521 ? kP521 : kP256);
  if (curve == k25519) {
    Secret random(std::string(32, 0));
    RAND_bytes(Of(&random.s), 32);
    pair->reset(EVP_PKEY_new_raw_private_key(wanted.Has(kPurpose, kAgree) ? EVP_PKEY_X25519 : EVP_PKEY_ED25519, nullptr, random.data(), 32));
    return *pair ? kGood : kUnknown;
  }
  static constexpr int kNames[] = {NID_secp224r1, NID_X9_62_prime256v1, NID_secp384r1, NID_secp521r1};
  bssl::UniquePtr<EC_KEY> ec(EC_KEY_new_by_curve_name(kNames[curve]));
  return ec && EC_KEY_generate_key(ec.get()) && EVP_PKEY_set1_EC_KEY(pair->get(), ec.get()) ? kGood : kUnknown;
}

// What there is to know of a pair, beside what the app said.
Said Describe(EVP_PKEY* pair, Rules* rules) {
  static constexpr int kSizes[] = {224, 256, 384, 521, 256};
  if (rules->Get(kAlgorithm, 0) == kRsa) {
    if (EVP_PKEY_id(pair) != EVP_PKEY_RSA) return kInvalidKey;
    if (!rules->Find(kKeySize)) rules->Add(kKeySize, EVP_PKEY_bits(pair));
    return rules->Get(kKeySize, 0) == EVP_PKEY_bits(pair) ? kGood : kInvalidKey;
  }
  const int curve = CurveOf(pair);
  if (curve < 0) return kInvalidKey;
  if (!rules->Find(kCurve)) rules->Add(kCurve, curve);
  if (!rules->Find(kKeySize)) rules->Add(kKeySize, kSizes[curve]);
  return rules->Get(kCurve, -1) == curve ? kGood : kInvalidKey;
}

enum { kGenerated = 0, kImported = 2, kSecurelyImported = 4 };  // KeyOrigin

Said Make(const std::string& app, const std::string& alias, Rules rules, int origin, const Secret& data, Key* key) {
  const bool imported = origin != kGenerated;
  if (const Said s = MayMake(rules, imported)) return s;
  const int64_t algorithm = rules.Get(kAlgorithm, 0);
  key->alias = alias;
  Secret secret;
  if (algorithm == kRsa || algorithm == kEc) {
    bssl::UniquePtr<EVP_PKEY> pair;
    if (imported) pair = Pair(data);
    else if (const Said s = NewPair(rules, &pair)) return s;
    if (!pair) return kInvalidKey;
    if (const Said s = Describe(pair.get(), &rules)) return s;
    bssl::ScopedCBB cbb;
    if (!CBB_init(cbb.get(), 2048) || !EVP_marshal_private_key(cbb.get(), pair.get()) || !Certificate(pair.get(), rules, &key->certificate)) return kUnknown;
    secret.s = From(cbb.get());
  } else {
    const int64_t size = rules.Get(kKeySize, 0);
    if (imported) {
      const int64_t bits = algorithm == kTripleDes && data.s.size() == 24 ? 168 : static_cast<int64_t>(data.s.size()) * 8;
      if (!rules.Find(kKeySize)) rules.Add(kKeySize, bits);
      if (rules.Get(kKeySize, 0) != bits) return kUnsupportedSize;
      Rules sized = rules;
      if (const Said s = MayMake(sized, false)) return s;
      secret.s = data.s;
    } else {
      // (Of the 192 bits of 3DES 168 count, and the size is that.)
      secret.s.resize(algorithm == kTripleDes ? 24 : static_cast<size_t>(size / 8));
      RAND_bytes(Of(&secret.s), secret.s.size());
    }
  }
  rules.Add(kOrigin, origin);
  key->rules = std::move(rules);
  key->left = static_cast<uint32_t>(key->rules.Get(kUses, 0));
  if (const Said s = Close(app, secret, key)) return s;
  const Turn turn(app);
  return turn ? Put(app, key) : kSystemError;
}

// What a list of ASN.1 says of a key: each value under the number of its tag.
bool ReadList(CBS* list, Rules* rules) {
  static constexpr uint32_t kTags[] = {kPurpose, kAlgorithm, kKeySize, kBlockMode, kDigest, kPadding, kCallerNonce, kLeastMac, kCurve, kExponent, kMaskDigest,
                                       kActiveFrom, kMakesUntil, kOpensUntil, kUses, kSecureId, kNoAuth, kAuthType, kAuthTimeout, kUnlocked, 0x700001FA, 0x700001FB, 0x700001FC};
  while (CBS_len(list) != 0) {
    CBS value, set;
    CBS_ASN1_TAG tag;
    if (!CBS_get_any_asn1(list, &value, &tag) || (tag | CBS_ASN1_TAG_NUMBER_MASK) != (CBS_ASN1_CONTEXT_SPECIFIC | CBS_ASN1_CONSTRUCTED | CBS_ASN1_TAG_NUMBER_MASK)) return false;
    const auto known = std::find_if(std::begin(kTags), std::end(kTags), [&](uint32_t one) { return (one & 0x0fffffff) == (tag & CBS_ASN1_TAG_NUMBER_MASK); });
    if (known == std::end(kTags)) return false;
    if (*known >> 28 == 7) {
      rules->all.emplace_back(*known, "");
      continue;
    }
    if (CBS_peek_asn1_tag(&value, CBS_ASN1_SET)) {
      if (!CBS_get_asn1(&value, &set, CBS_ASN1_SET)) return false;
      value = set;
    }
    while (CBS_len(&value) != 0) {
      uint64_t number;
      if (!CBS_get_asn1_uint64(&value, &number)) return false;
      rules->Add(*known, static_cast<int64_t>(number));
    }
  }
  return true;
}

// A key that a server closed for a key of this app (SecureKeyWrapper of Android): the app never sees it.
Said ImportWrapped(const std::string& app, const std::string& alias, const Which& which, const std::string& mask, const std::string& wrapped, Key* key) {
  Key wrapping;
  Secret secret;
  if (const Said s = Find(app, which, &wrapping)) return s;
  if (wrapping.closed.empty() || !wrapping.rules.Has(kPurpose, kWrap)) return kIncompatiblePurpose;
  if (wrapping.rules.Get(kAlgorithm, 0) != kRsa) return kUnsupportedAlgorithm;
  if (!wrapping.rules.Has(kPadding, kOaep)) return kIncompatiblePadding;
  if (!wrapping.rules.Has(kDigest, kSha256)) return kIncompatibleDigest;
  if (const Said s = Open(app, wrapping, &secret)) return s;
  const bssl::UniquePtr<EVP_PKEY> pair = Pair(secret);

  CBS all, whole, transport, nonce, description, said, list, closed, sum;
  uint64_t version, format;
  CBS_init(&all, Of(wrapped), wrapped.size());
  if (!pair || !CBS_get_asn1(&all, &whole, CBS_ASN1_SEQUENCE) || CBS_len(&all) != 0 || !CBS_get_asn1_uint64(&whole, &version) || version != 0 ||
      !CBS_get_asn1(&whole, &transport, CBS_ASN1_OCTETSTRING) || !CBS_get_asn1(&whole, &nonce, CBS_ASN1_OCTETSTRING) ||
      !CBS_get_asn1_element(&whole, &description, CBS_ASN1_SEQUENCE) || !CBS_get_asn1(&whole, &closed, CBS_ASN1_OCTETSTRING) ||
      !CBS_get_asn1(&whole, &sum, CBS_ASN1_OCTETSTRING) || CBS_len(&whole) != 0) return kInvalidArgument;
  const std::string more(reinterpret_cast<const char*>(CBS_data(&description)), CBS_len(&description));

  Secret way(std::string(static_cast<size_t>(EVP_PKEY_size(pair.get())), 0));
  size_t length = way.s.size();
  const bssl::UniquePtr<EVP_PKEY_CTX> c(EVP_PKEY_CTX_new(pair.get(), nullptr));
  if (!c || !EVP_PKEY_decrypt_init(c.get()) || !EVP_PKEY_CTX_set_rsa_padding(c.get(), RSA_PKCS1_OAEP_PADDING) ||
      !EVP_PKEY_CTX_set_rsa_oaep_md(c.get(), EVP_sha256()) || !EVP_PKEY_CTX_set_rsa_mgf1_md(c.get(), EVP_sha1()) ||
      !EVP_PKEY_decrypt(c.get(), Of(&way.s), &length, CBS_data(&transport), CBS_len(&transport))) return kInvalidArgument;
  if (length != 32 || mask.size() != 32 || CBS_len(&nonce) != 12 || CBS_len(&sum) != 16) return kInvalidArgument;
  for (size_t i = 0; i < length; i++) way.s[i] ^= mask[i];

  bssl::ScopedEVP_AEAD_CTX gcm;
  std::string given(reinterpret_cast<const char*>(CBS_data(&closed)), CBS_len(&closed));
  given.append(reinterpret_cast<const char*>(CBS_data(&sum)), CBS_len(&sum));
  Secret open(std::string(given.size(), 0));
  size_t size = 0;
  if (!EVP_AEAD_CTX_init(gcm.get(), EVP_aead_aes_256_gcm(), way.data(), 32, 16, nullptr)) return kUnknown;
  if (!EVP_AEAD_CTX_open(gcm.get(), Of(&open.s), &size, open.s.size(), CBS_data(&nonce), CBS_len(&nonce), Of(given), given.size(), Of(more), more.size())) return kNotVerified;
  const Secret data(open.s.substr(0, size));

  Rules rules;
  if (!CBS_get_asn1(&description, &said, CBS_ASN1_SEQUENCE) || !CBS_get_asn1_uint64(&said, &format) || !CBS_get_asn1(&said, &list, CBS_ASN1_SEQUENCE) ||
      !ReadList(&list, &rules)) return kInvalidArgument;
  // The server does not know the numbers of the person's lock and body.  It says only which of them it means.
  if (const std::string* found = rules.Find(kSecureId)) {
    const int64_t kinds = Rules::Number(*found);
    uint64_t lock = 0, body = 0;
    WhoIds(&lock, &body);
    rules.all.erase(std::remove_if(rules.all.begin(), rules.all.end(), [](const auto& one) { return one.first == kSecureId; }), rules.all.end());
    if ((kinds & 1) && lock) rules.Add(kSecureId, static_cast<int64_t>(lock));
    if ((kinds & 2) && body) rules.Add(kSecureId, static_cast<int64_t>(body));
    if (!rules.Find(kSecureId)) return kInvalidArgument;  // (without a lock the key would be open to everybody)
  }
  return Make(app, alias, std::move(rules), kSecurelyImported, data, key);
}

// ---------------------------------------------------------------- one use of a key
class Use {
 public:
  virtual ~Use() = default;
  virtual Said Add(const std::string&) { return kInvalidArgument; }  // what is signed with it and not closed
  virtual Said More(const std::string& in, std::string* out) = 0;
  virtual Said End(const std::string& signature, std::string* out) = 0;

  SRWLOCK lock = SRWLOCK_INIT;
  bool over = false;
  uint64_t number = 0;
  struct Person {
    uint64_t asks = 0;  // the person has to show who they are, for this very use
    int kinds = 0;
  } person;
  uint64_t counts = 0;  // the key of which one use less is left then
};

class CipherUse : public Use {
 public:
  Said Begin(const Secret& secret, const Rules& key, const Rules& wanted, Out* tell) {
    const bool aes = key.Get(kAlgorithm, 0) == kAes, encrypt = wanted.Get(kPurpose, 0) == kEncrypt;
    const int64_t mode = wanted.Get(kBlockMode, 0);
    const size_t size = secret.s.size();
    const EVP_CIPHER* how = !aes ? size != 24 ? nullptr : mode == kCbc ? EVP_des_ede3_cbc() : EVP_des_ede3()
        : mode == kEcb ? size == 16 ? EVP_aes_128_ecb() : size == 24 ? EVP_aes_192_ecb() : size == 32 ? EVP_aes_256_ecb() : nullptr
        : mode == kCbc ? size == 16 ? EVP_aes_128_cbc() : size == 24 ? EVP_aes_192_cbc() : size == 32 ? EVP_aes_256_cbc() : nullptr
        : mode == kCtr ? size == 16 ? EVP_aes_128_ctr() : size == 24 ? EVP_aes_192_ctr() : size == 32 ? EVP_aes_256_ctr() : nullptr
                       : size == 16 ? EVP_aes_128_gcm() : size == 24 ? EVP_aes_192_gcm() : size == 32 ? EVP_aes_256_gcm() : nullptr;
    if (!how) return kUnsupportedSize;
    std::string nonce = wanted.Find(kNonce) ? *wanted.Find(kNonce) : "";
    if (nonce.empty() && mode != kEcb) {
      if (!encrypt) return kMissingNonce;
      nonce.resize(mode == kGcm ? 12 : aes ? 16 : 8);
      RAND_bytes(Of(&nonce), nonce.size());
    }
    if (encrypt) *tell = Out{nonce};
    encrypt_ = encrypt;
    padded_ = wanted.Get(kPadding, kNoPadding) == kPkcs7;
    sum_ = mode == kGcm ? static_cast<size_t>(wanted.Get(kMacLength, 128)) / 8 : 0;
    return EVP_CipherInit_ex(c_.get(), how, nullptr, nullptr, nullptr, encrypt) &&
                   (mode != kGcm || EVP_CIPHER_CTX_ctrl(c_.get(), EVP_CTRL_AEAD_SET_IVLEN, static_cast<int>(nonce.size()), nullptr)) &&
                   EVP_CipherInit_ex(c_.get(), nullptr, nullptr, secret.data(), nonce.empty() ? nullptr : Of(nonce), encrypt) &&
                   EVP_CIPHER_CTX_set_padding(c_.get(), padded_)
               ? kGood : kUnknown;
  }
  Said Add(const std::string& in) override {
    int n;
    return sum_ && !began_ && EVP_CipherUpdate(c_.get(), nullptr, &n, Of(in), static_cast<int>(in.size())) ? kGood : kInvalidArgument;
  }
  Said More(const std::string& in, std::string* out) override {
    began_ = began_ || !in.empty();
    if (encrypt_ || !sum_) return Work(in, out);
    // The end of all is the sum, and nobody says before where the end is.
    held_ += in;
    if (held_.size() <= sum_) return kGood;
    const std::string now = held_.substr(0, held_.size() - sum_);
    held_.erase(0, now.size());
    return Work(now, out);
  }
  Said End(const std::string&, std::string* out) override {
    if (sum_ && !encrypt_) {
      if (held_.size() != sum_) return kInputLength;
      if (!EVP_CIPHER_CTX_ctrl(c_.get(), EVP_CTRL_AEAD_SET_TAG, static_cast<int>(sum_), Of(&held_))) return kUnknown;
    }
    uint8_t last[EVP_MAX_BLOCK_LENGTH];
    int n = 0;
    if (!EVP_CipherFinal_ex(c_.get(), last, &n)) return sum_ ? kNotVerified : padded_ && !encrypt_ && whole_ % EVP_CIPHER_CTX_block_size(c_.get()) == 0 ? kInvalidArgument : kInputLength;
    out->append(reinterpret_cast<char*>(last), n);
    if (sum_ && encrypt_) {
      if (!EVP_CIPHER_CTX_ctrl(c_.get(), EVP_CTRL_AEAD_GET_TAG, static_cast<int>(sum_), last)) return kUnknown;
      out->append(reinterpret_cast<char*>(last), sum_);
    }
    return kGood;
  }

 private:
  Said Work(const std::string& in, std::string* out) {
    whole_ += in.size();
    std::string part(in.size() + EVP_MAX_BLOCK_LENGTH, 0);
    int n = 0;
    if (!in.empty() && !EVP_CipherUpdate(c_.get(), Of(&part), &n, Of(in), static_cast<int>(in.size()))) return kUnknown;
    out->append(part, 0, n);
    return kGood;
  }
  bssl::ScopedEVP_CIPHER_CTX c_;
  bool encrypt_ = false, padded_ = false, began_ = false;
  size_t sum_ = 0;
  uint64_t whole_ = 0;
  std::string held_;
};

class MacUse : public Use {
 public:
  Said Begin(const Secret& secret, const Rules& wanted) {
    length_ = static_cast<size_t>(wanted.Get(kMacLength, 0)) / 8;
    return HMAC_Init_ex(c_.get(), secret.data(), secret.s.size(), Digest(wanted.Get(kDigest, 0)), nullptr) ? kGood : kUnknown;
  }
  Said More(const std::string& in, std::string*) override { return HMAC_Update(c_.get(), Of(in), in.size()) ? kGood : kUnknown; }
  Said End(const std::string& signature, std::string* out) override {
    uint8_t sum[EVP_MAX_MD_SIZE];
    unsigned n = 0;
    if (!HMAC_Final(c_.get(), sum, &n) || length_ > n) return kUnknown;
    if (signature.empty()) {
      out->assign(reinterpret_cast<char*>(sum), length_);
      return kGood;
    }
    return signature.size() == length_ && CRYPTO_memcmp(signature.data(), sum, length_) == 0 ? kGood : kNotVerified;
  }

 private:
  bssl::ScopedHMAC_CTX c_;
  size_t length_ = 0;
};

// Signing what is summed up on the way.
class SignUse : public Use {
 public:
  Said Begin(EVP_PKEY* pair, const Rules& wanted) {
    const EVP_MD* digest = Digest(wanted.Get(kDigest, 0));
    EVP_PKEY_CTX* more = nullptr;
    if (!EVP_DigestSignInit(c_.get(), &more, digest, nullptr, pair)) return kUnknown;
    return wanted.Get(kPadding, 0) != kPss || (EVP_PKEY_CTX_set_rsa_padding(more, RSA_PKCS1_PSS_PADDING) &&
                                               EVP_PKEY_CTX_set_rsa_pss_saltlen(more, RSA_PSS_SALTLEN_DIGEST) && EVP_PKEY_CTX_set_rsa_mgf1_md(more, digest))
               ? kGood : kUnknown;
  }
  Said More(const std::string& in, std::string*) override { return EVP_DigestSignUpdate(c_.get(), Of(in), in.size()) ? kGood : kUnknown; }
  Said End(const std::string&, std::string* out) override {
    size_t size = 0;
    if (!EVP_DigestSignFinal(c_.get(), nullptr, &size)) return kUnknown;
    out->resize(size);
    if (!EVP_DigestSignFinal(c_.get(), Of(out), &size)) return kUnknown;
    out->resize(size);
    return kGood;
  }

 private:
  bssl::ScopedEVP_MD_CTX c_;
};

// What needs all of its input at once.
class WholeUse : public Use {
 public:
  WholeUse(bssl::UniquePtr<EVP_PKEY> pair, const Rules& wanted) : pair_(std::move(pair)), wanted_(wanted) {}
  Said More(const std::string& in, std::string*) override {
    if (all_.s.size() + in.size() > kMostHeld) return kTooMuch;
    all_.s += in;
    return kGood;
  }
  Said End(const std::string&, std::string* out) override {
    const int64_t purpose = wanted_.Get(kPurpose, 0);
    if (purpose == kAgree) return Agree(out);
    if (const RSA* rsa = EVP_PKEY_get0_RSA(pair_.get())) return purpose == kSign ? Raw(const_cast<RSA*>(rsa), out) : Decrypt(const_cast<RSA*>(rsa), out);
    size_t size = 0;
    if (EVP_PKEY_id(pair_.get()) == EVP_PKEY_ED25519) {
      bssl::ScopedEVP_MD_CTX c;
      size = 64;
      out->resize(size);
      return EVP_DigestSignInit(c.get(), nullptr, nullptr, nullptr, pair_.get()) && EVP_DigestSign(c.get(), Of(out), &size, all_.data(), all_.s.size()) ? kGood : kUnknown;
    }
    const EC_KEY* ec = EVP_PKEY_get0_EC_KEY(pair_.get());
    if (!ec) return kUnknown;
    unsigned length = 0;
    out->resize(ECDSA_size(ec));
    if (!ECDSA_sign(0, all_.data(), all_.s.size(), Of(out), &length, ec)) return kInvalidArgument;
    out->resize(length);
    return kGood;
  }

 private:
  Said Agree(std::string* out) {
    CBS cbs;
    CBS_init(&cbs, all_.data(), all_.s.size());
    const bssl::UniquePtr<EVP_PKEY> other(EVP_parse_public_key(&cbs));
    const bssl::UniquePtr<EVP_PKEY_CTX> c(EVP_PKEY_CTX_new(pair_.get(), nullptr));
    size_t size = 0;
    if (!other || !c || !EVP_PKEY_derive_init(c.get()) || !EVP_PKEY_derive_set_peer(c.get(), other.get()) || !EVP_PKEY_derive(c.get(), nullptr, &size)) return kInvalidArgument;
    out->resize(size);
    if (!EVP_PKEY_derive(c.get(), Of(out), &size)) return kInvalidArgument;
    out->resize(size);
    return kGood;
  }
  // As many bytes as the key has.
  bool Fill(size_t size) {
    if (all_.s.size() > size) return false;
    all_.s.insert(0, size - all_.s.size(), 0);
    return true;
  }
  Said Raw(RSA* rsa, std::string* out) {
    const size_t size = RSA_size(rsa);
    const bool none = wanted_.Get(kPadding, 0) == kNoPadding;
    if (none ? !Fill(size) : all_.s.size() + 11 > size) return kInputLength;
    size_t length = 0;
    out->resize(size);
    if (!RSA_sign_raw(rsa, &length, Of(out), size, all_.data(), all_.s.size(), none ? RSA_NO_PADDING : RSA_PKCS1_PADDING)) return kInvalidArgument;
    out->resize(length);
    return kGood;
  }
  Said Decrypt(RSA* rsa, std::string* out) {
    const size_t size = RSA_size(rsa);
    const int64_t padding = wanted_.Get(kPadding, 0);
    if (!Fill(size)) return kInputLength;
    const bssl::UniquePtr<EVP_PKEY_CTX> c(EVP_PKEY_CTX_new(pair_.get(), nullptr));
    size_t length = size;
    out->resize(size);
    if (!c || !EVP_PKEY_decrypt_init(c.get()) ||
        !EVP_PKEY_CTX_set_rsa_padding(c.get(), padding == kOaep ? RSA_PKCS1_OAEP_PADDING : padding == kPkcs1Encrypt ? RSA_PKCS1_PADDING : RSA_NO_PADDING)) return kUnknown;
    if (padding == kOaep && (!EVP_PKEY_CTX_set_rsa_oaep_md(c.get(), Digest(wanted_.Get(kDigest, kSha1))) ||
                             !EVP_PKEY_CTX_set_rsa_mgf1_md(c.get(), Digest(wanted_.Get(kMaskDigest, kSha1))))) return kUnknown;
    if (!EVP_PKEY_decrypt(c.get(), Of(out), &length, all_.data(), all_.s.size())) {
      out->clear();
      return kInvalidArgument;
    }
    out->resize(length);
    return kGood;
  }

  bssl::UniquePtr<EVP_PKEY> pair_;
  const Rules wanted_;
  Secret all_;
};

// A certificate of Windows that the person gave to this app (certificates.cc).  Its number has the highest bit.
bool IsOfWindows(const Which& which) { return which.by_id && which.id >> 63; }

Said OfWindows(const std::string& app, const Which& which, Key* key) {
  if (!CertificateGiven(app, which.id, &key->certificate, &key->chain)) return kNotFound;
  CBS all, body, whole, skipped;
  CBS_init(&all, Of(key->certificate), key->certificate.size());
  // The key is behind the version, the number, the way, whoever made it, the times and the name.
  if (!CBS_get_asn1(&all, &whole, CBS_ASN1_SEQUENCE) || !CBS_get_asn1(&whole, &body, CBS_ASN1_SEQUENCE) ||
      !CBS_get_optional_asn1(&body, &skipped, nullptr, CBS_ASN1_CONSTRUCTED | CBS_ASN1_CONTEXT_SPECIFIC | 0) || !CBS_get_asn1(&body, &skipped, CBS_ASN1_INTEGER)) return kInvalidKey;
  for (int i = 0; i < 4; i++) if (!CBS_get_asn1(&body, &skipped, CBS_ASN1_SEQUENCE)) return kInvalidKey;
  const bssl::UniquePtr<EVP_PKEY> open(EVP_parse_public_key(&body));
  if (!open) return kUnsupportedAlgorithm;
  key->id = which.id;
  key->when = Now();
  key->closed = "in Windows";
  const bool rsa = EVP_PKEY_id(open.get()) == EVP_PKEY_RSA;
  key->rules.Add(kPurpose, kSign);
  key->rules.Add(kAlgorithm, rsa ? kRsa : kEc);
  key->rules.Add(kKeySize, EVP_PKEY_bits(open.get()));
  for (const int digest : {kNoDigest, kSha1, kSha256, kSha384, kSha512}) key->rules.Add(kDigest, digest);
  if (rsa) {
    // (Whoever speaks TLS pads by itself, and wants only the last step of the key.)
    for (const int padding : {kNoPadding, kPkcs1Sign, kPss}) key->rules.Add(kPadding, padding);
  } else {
    const EC_KEY* ec = EVP_PKEY_get0_EC_KEY(open.get());
    const int curve = ec ? EC_GROUP_get_curve_name(EC_KEY_get0_group(ec)) : 0;
    if (curve != NID_X9_62_prime256v1 && curve != NID_secp384r1 && curve != NID_secp521r1) return kUnsupportedAlgorithm;
    key->rules.Add(kCurve, curve == NID_X9_62_prime256v1 ? kP256 : curve == NID_secp384r1 ? kP384 : kP521);
  }
  key->rules.all.emplace_back(kNoAuth, "");
  key->rules.Add(kOrigin, kImported);
  return kGood;
}

class WindowsUse : public Use {
 public:
  WindowsUse(const std::string& app, const Key& key, const Rules& wanted)
      : app_(app), id_(key.id), size_(static_cast<size_t>(key.rules.Get(kKeySize, 0) + 7) / 8), wanted_(wanted) {}
  Said More(const std::string& in, std::string*) override {
    if (all_.size() + in.size() > kMostHeld) return kTooMuch;
    all_ += in;
    return kGood;
  }
  Said End(const std::string&, std::string* out) override {
    const int64_t digest = wanted_.Get(kDigest, kNoDigest);
    if (wanted_.Get(kPadding, 0) == kNoPadding) {
      if (all_.size() > size_) return kInputLength;
      all_.insert(0, size_ - all_.size(), 0);
      return CertificateRaw(app_, id_, all_, out) ? kGood : kUnknown;
    }
    if (const EVP_MD* how = Digest(digest)) {
      std::string sum(EVP_MD_size(how), 0);
      if (!EVP_Digest(all_.data(), all_.size(), Of(&sum), nullptr, how, nullptr)) return kUnknown;
      all_ = std::move(sum);
    }
    const wchar_t* name = digest == kSha1 ? L"SHA1" : digest == kSha256 ? L"SHA256" : digest == kSha384 ? L"SHA384" : digest == kSha512 ? L"SHA512" : nullptr;
    std::string signature;
    if (!CertificateSigns(app_, id_, name, wanted_.Get(kPadding, 0) == kPss, all_, &signature)) return kUnknown;
    if (wanted_.Find(kPadding)) {
      *out = std::move(signature);
      return kGood;
    }
    // Two numbers, as others write them.
    bssl::ScopedCBB cbb;
    const bssl::UniquePtr<ECDSA_SIG> both(ECDSA_SIG_new());
    const size_t half = signature.size() / 2;
    if (!both || !ECDSA_SIG_set0(both.get(), BN_bin2bn(Of(signature), half, nullptr), BN_bin2bn(Of(signature) + half, half, nullptr)) ||
        !CBB_init(cbb.get(), 160) || !ECDSA_SIG_marshal(cbb.get(), both.get()) || !CBB_flush(cbb.get())) return kUnknown;
    *out = From(cbb.get());
    return kGood;
  }

 private:
  const std::string app_;
  const uint64_t id_;
  const size_t size_;  // of the key, in bytes
  const Rules wanted_;
  std::string all_;
};

SRWLOCK g_uses_lock = SRWLOCK_INIT;
std::vector<std::shared_ptr<Use>> g_uses;  // the oldest first

// What the key demands of the person before it is used.
Said Demands(const Rules& key, Use::Person* use) {
  if (!key.Find(kSecureId)) return kGood;
  uint64_t lock = 0, body = 0;
  WhoIds(&lock, &body);
  if (!(lock && key.Has(kSecureId, static_cast<int64_t>(lock))) && !(body && key.Has(kSecureId, static_cast<int64_t>(body)))) return kInvalidated;
  use->kinds = static_cast<int>(key.Get(kAuthType, 3));
  const int64_t seconds = key.Get(kAuthTimeout, 0);
  if (seconds > 0) return WhoLately(use->kinds, seconds) ? kGood : kNobody;
  RAND_bytes(reinterpret_cast<uint8_t*>(&use->asks), sizeof use->asks);
  use->asks |= 1;
  return kGood;
}

Said Begin(const std::string& app, const Which& which, const Rules& wanted, Out* out) {
  Key key;
  const bool windows = IsOfWindows(which);
  if (const Said s = windows ? OfWindows(app, which, &key) : Find(app, which, &key)) return s;
  if (key.closed.empty()) return kIncompatiblePurpose;  // only a certificate
  if (const Said s = MayUse(key.rules, wanted)) return s;
  const int64_t algorithm = key.rules.Get(kAlgorithm, 0), digest = wanted.Get(kDigest, kNoDigest);
  Secret secret;
  Out nonce;
  std::shared_ptr<Use> use;
  const auto open = [&] { return Open(app, key, &secret); };
  Use::Person person;
  if (const Said s = Demands(key.rules, &person)) return s;
  if (windows) {
    use = std::make_shared<WindowsUse>(app, key, wanted);
  } else if (algorithm == kAes || algorithm == kTripleDes) {
    if (const Said s = open()) return s;
    auto one = std::make_shared<CipherUse>();
    if (const Said s = one->Begin(secret, key.rules, wanted, &nonce)) return s;
    use = std::move(one);
  } else if (algorithm == kHmac) {
    if (const Said s = open()) return s;
    auto one = std::make_shared<MacUse>();
    if (const Said s = one->Begin(secret, wanted)) return s;
    use = std::move(one);
  } else {
    if (const Said s = open()) return s;
    bssl::UniquePtr<EVP_PKEY> pair = Pair(secret);
    if (!pair) return kInvalidKey;
    if (wanted.Get(kPurpose, 0) == kSign && digest != kNoDigest) {
      auto one = std::make_shared<SignUse>();
      if (const Said s = one->Begin(pair.get(), wanted)) return s;
      use = std::move(one);
    } else {
      use = std::make_shared<WholeUse>(std::move(pair), wanted);
    }
  }
  use->person = person;
  if (key.rules.Find(kUses)) use->counts = key.id;
  RAND_bytes(reinterpret_cast<uint8_t*>(&use->number), sizeof use->number);
  out->Long(use->number);
  out->Long(person.asks);
  out->Bytes(nonce.all);
  Lock lock(&g_uses_lock);
  if (g_uses.size() >= kMostUses) g_uses.erase(g_uses.begin());
  g_uses.push_back(std::move(use));
  return kGood;
}

// One use less is left, before the app has what came out of it.  The last one takes the key away.
Said Count(const std::string& app, uint64_t id) {
  const Turn turn(app);
  if (!turn) return kSystemError;
  Key key;
  const State how = Load(app, id, &key);
  if (how == State::kGone) return kInvalidKey;  // another use was the last one
  if (how != State::kWhole) return kSystemError;
  if (key.left <= 1) return DeleteReplaced(app, key.alias) && Delete(app, id) ? kGood : kSystemError;
  key.left--;
  return Save(app, key);
}

enum Verb : uint32_t { kList = 1, kFind, kMake, kImport, kDelete, kCertify, kBegin, kAdd, kMore, kEnd, kDrop, kAdopt, kBroken, kImportWrapped };

Said Go(const std::string& app, Verb verb, In* in, Out* out) {
  const uint64_t number = in->Long();
  const std::string given = in->Bytes(), signature = in->Bytes();
  if (!in->good) return kInvalidArgument;
  std::shared_ptr<Use> use;
  {
    Lock lock(&g_uses_lock);
    for (const auto& one : g_uses) if (one->number == number) use = one;
  }
  if (!use) return kNoHandle;
  Lock lock(&use->lock);
  if (use->over) return kNoHandle;
  if (verb != kDrop) {
    if (given.size() > kMost || signature.size() > kMost) return kTooMuch;  // (it goes on after that)
    if (use->person.asks && !WhoAllowed(use->person.asks, use->person.kinds)) return kNobody;
  }
  std::string result;
  Said said = verb == kAdd ? use->Add(given) : verb == kMore || (verb == kEnd && !given.empty()) ? use->More(given, &result) : kGood;
  if (!said && verb == kEnd) said = use->End(signature, &result);
  if (!said && verb == kEnd && use->counts) said = Count(app, use->counts);
  if (said || verb == kEnd || verb == kDrop) {
    use->over = true;
    if (use->person.asks) WhoUsed(use->person.asks);
    Lock all(&g_uses_lock);
    g_uses.erase(std::remove(g_uses.begin(), g_uses.end(), use), g_uses.end());
  }
  if (!said) out->Bytes(result);
  OPENSSL_cleanse(result.data(), result.size());
  return said;
}

// A key that an older engine kept: Java can read what that wrote.  It has the same number afterwards.
Said Adopt(const std::string& app, In* in) {
  Key key;
  key.id = in->Long();
  key.alias = in->Bytes();
  key.when = static_cast<int64_t>(in->Long());
  key.certificate = in->Bytes();
  key.chain = in->Bytes();
  if (!key.rules.Read(in)) return kInvalidArgument;
  const uint32_t how = in->Number();  // 0: there is only a certificate, 1: open, 2: Windows closed it
  Secret kept(in->Bytes()), secret;
  if (!in->good || how > 2) return kInvalidArgument;
  if (how == 2) {
    const int64_t done = SealFor(false, "android-windows-engine: a key of " + app, kept.s, &secret.s);
    if (done != 0 && done != -kEPERM) return kSystemError;
    // (What Windows can never open here stays as it is: the app hears so when it uses this key, and has the others.)
    if (done != 0) key.closed = kept.s;
  } else if (how == 1) {
    secret.s = kept.s;
  }
  key.left = static_cast<uint32_t>(key.rules.Get(kUses, 0));
  if (how != 0 && key.closed.empty()) {
    if (const Said s = Close(app, secret, &key)) return s;
  }
  const Turn turn(app);
  if (!turn) return kSystemError;
  // (Another process of the app may have done it meanwhile, and the key may have been used since.)
  Key now;
  return Load(app, key.id, &now) == State::kOlder ? Save(app, key) : kGood;
}

// A file of an older engine that is not whole.  The app hears so until it makes a new key of that name, and what is left
// of the file is kept.
Said Broken(const std::string& app, uint64_t id, const std::string& alias) {
  const Turn turn(app);
  if (!turn) return kSystemError;
  Key now;
  if (Load(app, id, &now) != State::kOlder) return kGood;
  if (alias.empty()) {
    PutAside(app, id);
    return kGood;
  }
  Out all;
  std::string left;
  bool gone;
  if (!ReadWhole(FileOf(app, id), &left, &gone)) return gone ? kGood : kSystemError;
  for (const uint32_t n : {kMagic, kForm, 1u, 0u}) all.Number(Highest(n));  // (as long as nothing: that is not whole)
  all.Bytes(alias);
  all.Bytes(left);
  return Write(app, id, all.all);
}

Said Certify(const std::string& app, const Which& which, const std::string& certificate, const std::string& chain) {
  const Turn turn(app);
  if (!turn) return kSystemError;
  Key key;
  const Said found = Find(app, which, &key);
  if (found == kGood) {
    key.certificate = certificate;
    key.chain = chain;
    return Save(app, key);
  }
  if ((found != kNotFound && found != kCorrupted) || which.by_id) return found;
  key = Key();
  key.alias = which.alias;  // a certificate without a key
  key.certificate = certificate;
  key.chain = chain;
  return Put(app, &key);
}

Said Answer(const std::string& app, In* in, Out* out) {
  const Verb verb = static_cast<Verb>(in->Number());
  switch (verb) {
    case kList: {
      // (One that is made anew at this moment would be missing.)
      const Turn turn(app);
      if (!turn) return kSystemError;
      const std::shared_ptr<const Names> list = NamesOf(app);
      const Names& names = *list;
      if (!names.older.empty()) {
        // Java can read what they wrote.  (Not more than goes through at once; then it asks again.)
        Out files;
        uint32_t count = 0;
        for (const uint64_t id : names.older) {
          std::string all;
          bool gone;
          if (!ReadWhole(FileOf(app, id), &all, &gone)) {
            if (gone) continue;
            return kSystemError;
          }
          if (count && files.all.size() + all.size() > 1 << 18) break;
          files.Long(id);
          files.Bytes(all);
          count++;
        }
        out->Number(count);
        out->all += files.all;
        return kOlder;
      }
      if (names.unread) return kSystemError;
      out->Number(static_cast<uint32_t>(names.all.size()));
      for (const auto& [alias, id] : names.all) out->Bytes(alias);
      return kGood;
    }
    case kFind: {
      const Which which(in);
      Key key;
      if (!in->good) return kInvalidArgument;
      if (const Said s = IsOfWindows(which) ? OfWindows(app, which, &key) : Find(app, which, &key)) return s;
      Tell(key, out);
      return kGood;
    }
    case kMake:
    case kImport: {
      const std::string alias = in->Bytes();
      Rules rules;
      rules.Read(in);
      const Secret data(in->Bytes());
      if (!in->good || alias.empty()) return kInvalidArgument;
      if (!NamesOf(app)->older.empty()) return kOlder;
      Key key;
      if (const Said s = Make(app, alias, std::move(rules), verb == kImport ? kImported : kGenerated, data, &key)) return s;
      Tell(key, out);
      return kGood;
    }
    case kDelete: {
      const Which which(in);
      const Turn turn(app);
      Key key;
      if (!in->good) return kInvalidArgument;
      if (!turn) return kSystemError;
      const Said found = Find(app, which, &key);
      if (found == kCorrupted && !which.by_id) {
        const std::shared_ptr<const Names> list = NamesOf(app);
        const Names& names = *list;
        const auto bad = names.damaged.find(which.alias);
        if (bad == names.damaged.end()) return found;
        PutAside(app, bad->second);
        return kGood;
      }
      if (found) return found;
      // (The older one first: else it would be there again if this process were ended between them.)
      return DeleteReplaced(app, key.alias) && Delete(app, key.id) ? kGood : kSystemError;
    }
    case kCertify: {
      const Which which(in);
      const std::string certificate = in->Bytes(), chain = in->Bytes();
      return in->good ? Certify(app, which, certificate, chain) : kInvalidArgument;
    }
    case kBegin: {
      const Which which(in);
      Rules wanted;
      return wanted.Read(in) ? Begin(app, which, wanted, out) : kInvalidArgument;
    }
    case kAdd:
    case kMore:
    case kEnd:
    case kDrop:
      return Go(app, verb, in, out);
    case kAdopt:
      return Adopt(app, in);
    case kBroken: {
      const uint64_t id = in->Long();
      const std::string alias = in->Bytes();
      return in->good ? Broken(app, id, alias) : kInvalidArgument;
    }
    case kImportWrapped: {
      const std::string alias = in->Bytes();
      const Which which(in);
      const std::string mask = in->Bytes(), wrapped = in->Bytes();
      if (!in->good || alias.empty()) return kInvalidArgument;
      Key key;
      if (const Said s = ImportWrapped(app, alias, which, mask, wrapped, &key)) return s;
      Tell(key, out);
      return kGood;
    }
  }
  return kInvalidArgument;
}

}  // namespace

// `asked` and the answer are numbers and bytes, the lowest byte first.  The answer begins with what came of it.
int64_t KeeperAnswers(const std::string& app, const std::string& asked, std::string* answer) {
  if (app.empty() || app.find_first_of("/\\:") != std::string::npos || app[0] == '.') return -kEPERM;
  In in{asked};
  Out out, all;
  const Said said = Answer(app, &in, &out);
  all.Number(said);
  if (!said || said == kOlder) all.all += out.all;
  OPENSSL_cleanse(out.all.data(), out.all.size());
  *answer = std::move(all.all);
  return 0;
}
