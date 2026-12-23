// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// The voices of Windows, for framework/java/engine/Speech.java.
//
// /dev/engine/voices: one line for each, "its id\tits name\the-IL\tFemale".
//
// /dev/engine/speech: one write is what to say, words with a zero byte between them:
// "<id of the voice>", "<speed>", "<pitch>" (both in percent) and "<text>".  The reads
// after it give the sound, 16 bits for each of 22050 moments in a second, until its end.
#include "engine.h"

#include <sapi.h>

#include <algorithm>
#include <cmath>
#include <vector>

namespace {

constexpr GUID kVoice = {0x96749377, 0x3391, 0x11D2, {0x9E, 0xE3, 0x00, 0xC0, 0x4F, 0x79, 0x73, 0x96}};
constexpr GUID kCategory = {0xA910187F, 0x0C7A, 0x45AC, {0x92, 0xCC, 0x59, 0xED, 0xAF, 0xB7, 0x7B, 0x53}};
constexpr GUID kStream = {0x715D9C59, 0x4442, 0x11D2, {0x96, 0x05, 0x00, 0xC0, 0x4F, 0x8E, 0xE6, 0x28}};
constexpr GUID kWaves = {0xC31ADBAE, 0x527F, 0x4FF5, {0xA2, 0x30, 0xF6, 0x2B, 0xB6, 0x1F, 0xF7, 0x0C}};  // SPDFID_WaveFormatEx

template <typename T>
class Com {
 public:
  Com() = default;
  ~Com() {
    if (one_) one_->Release();
  }
  Com(const Com&) = delete;
  Com& operator=(const Com&) = delete;
  T* operator->() const { return one_; }
  T* get() const { return one_; }
  T** out() {
    if (one_) one_->Release();
    one_ = nullptr;
    return &one_;
  }
  void** any() { return reinterpret_cast<void**>(out()); }

 private:
  T* one_ = nullptr;
};

std::string Utf8(const wchar_t* w) {
  const int size = WideCharToMultiByte(CP_UTF8, 0, w, -1, nullptr, 0, nullptr, nullptr);
  std::string s(size > 0 ? size - 1 : 0, 0);
  WideCharToMultiByte(CP_UTF8, 0, w, -1, s.data(), size, nullptr, nullptr);
  return s;
}

std::wstring Wide(const std::string& s) {
  std::wstring w(MultiByteToWideChar(CP_UTF8, 0, s.data(), static_cast<int>(s.size()), nullptr, 0), 0);
  MultiByteToWideChar(CP_UTF8, 0, s.data(), static_cast<int>(s.size()), w.data(), static_cast<int>(w.size()));
  return w;
}

std::string Taken(LPWSTR text) {
  const std::string out = text ? Utf8(text) : "";
  CoTaskMemFree(text);
  return out;
}

struct Voice {
  std::string id, name, language, gender;
};

// Those that come with Windows are of two generations, and many people have voices of the first
// from others.  A voice that is in both is the same one.
constexpr const wchar_t* kPlaces[] = {L"HKEY_LOCAL_MACHINE\\SOFTWARE\\Microsoft\\Speech_OneCore\\Voices",
                                      L"HKEY_LOCAL_MACHINE\\SOFTWARE\\Microsoft\\Speech\\Voices"};

// Calls "each" with every voice until it answers true.
template <typename F>
HRESULT Look(F each) {
  HRESULT last = S_OK;
  for (const wchar_t* place : kPlaces) {
    Com<ISpObjectTokenCategory> category;
    last = CoCreateInstance(kCategory, nullptr, CLSCTX_INPROC_SERVER, __uuidof(ISpObjectTokenCategory), category.any());
    if (FAILED(last)) return last;
    if (FAILED(category->SetId(place, FALSE))) continue;  // (Windows is without this generation)
    Com<IEnumSpObjectTokens> all;
    last = category->EnumTokens(nullptr, nullptr, all.out());
    if (FAILED(last)) return last;
    for (;;) {
      Com<ISpObjectToken> token;
      if (last != S_OK || all.get() == nullptr || all->Next(1, token.out(), nullptr) != S_OK) break;
      if (each(token.get())) return S_OK;
    }
  }
  return S_OK;
}

HRESULT List(std::vector<Voice>* out) {
  return Look([&](ISpObjectToken* token) {
    LPWSTR text = nullptr;
    Voice v;
    if (FAILED(token->GetId(&text))) return false;
    v.id = Taken(text);
    Com<ISpDataKey> facts;
    if (FAILED(token->OpenKey(L"Attributes", facts.out()))) return false;
    const auto fact = [&](const wchar_t* name) {
      LPWSTR value = nullptr;
      return SUCCEEDED(facts->GetStringValue(name, &value)) ? Taken(value) : std::string();
    };
    v.name = fact(L"Name");
    v.gender = fact(L"Gender");
    // "40D", or "409;9" for one that also speaks for others: the first is its own.
    wchar_t language[LOCALE_NAME_MAX_LENGTH];
    const LCID number = strtoul(fact(L"Language").c_str(), nullptr, 16);
    if (number == 0 || !LCIDToLocaleName(number, language, LOCALE_NAME_MAX_LENGTH, 0)) return false;
    v.language = Utf8(language);
    for (const Voice& o : *out) {
      if (o.language == v.language && v.name.starts_with(o.name)) return false;  // "Microsoft Zira", "Microsoft Zira Desktop"
    }
    out->push_back(v);
    return false;
  });
}

HRESULT Say(const std::string& id, double speed, double pitch, const std::string& text, std::string* out) {
  Com<ISpVoice> voice;
  Com<IStream> memory;
  Com<ISpStream> stream;
  HRESULT e = CoCreateInstance(kVoice, nullptr, CLSCTX_INPROC_SERVER, __uuidof(ISpVoice), voice.any());
  if (SUCCEEDED(e)) e = CreateStreamOnHGlobal(nullptr, TRUE, memory.out());
  if (SUCCEEDED(e)) e = CoCreateInstance(kStream, nullptr, CLSCTX_INPROC_SERVER, __uuidof(ISpStream), stream.any());
  if (FAILED(e)) return e;
  WAVEFORMATEX format = {.wFormatTag = WAVE_FORMAT_PCM, .nChannels = 1, .nSamplesPerSec = 22050, .nAvgBytesPerSec = 44100,
                         .nBlockAlign = 2, .wBitsPerSample = 16, .cbSize = 0};
  if (FAILED(e = stream->SetBaseStream(memory.get(), kWaves, &format))) return e;
  bool found = false;
  e = Look([&](ISpObjectToken* token) {
    LPWSTR name = nullptr;
    if (FAILED(token->GetId(&name)) || Taken(name) != id) return false;
    e = voice->SetVoice(token);
    return found = true;
  });
  if (FAILED(e)) return e;
  if (!found) return HRESULT_FROM_WIN32(ERROR_NOT_FOUND);
  if (FAILED(e = voice->SetOutput(stream.get(), TRUE))) return e;
  // Ten steps are three times as fast.  Of the pitch, 24 are an octave, and 10 is the most.
  voice->SetRate(static_cast<long>(std::lround(std::clamp(10 * std::log(speed) / std::log(3.0), -10.0, 10.0))));
  std::string words = "<pitch absmiddle=\"" + std::to_string(std::lround(std::clamp(24 * std::log2(pitch), -10.0, 10.0))) + "\"/>";
  for (const char c : text) {
    if (c == '&') words += "&amp;";
    else if (c == '<') words += "&lt;";
    else if (c == '>') words += "&gt;";
    else if (static_cast<unsigned char>(c) < ' ') words += ' ';
    else words += c;
  }
  if (FAILED(e = voice->Speak(Wide(words).c_str(), SPF_DEFAULT | SPF_IS_XML, nullptr))) return e;
  HGLOBAL block = nullptr;
  STATSTG size = {};
  if (FAILED(e = GetHGlobalFromStream(memory.get(), &block)) || FAILED(e = memory->Stat(&size, STATFLAG_NONAME))) return e;
  if (const void* bytes = GlobalLock(block)) {
    out->assign(static_cast<const char*>(bytes), size.cbSize.QuadPart);
    GlobalUnlock(block);
  }
  return S_OK;
}

// COM wants a thread that it may keep things for, and the one that asks belongs to Android.
template <typename F>
HRESULT Aside(F work) {
  struct Task {
    F* work;
    HRESULT result;
  } task = {&work, E_FAIL};
  const HANDLE thread = CreateThread(nullptr, 0, [](void* data) -> DWORD {
    Task* t = static_cast<Task*>(data);
    t->result = CoInitializeEx(nullptr, COINIT_MULTITHREADED);
    if (FAILED(t->result)) return 0;
    t->result = (*t->work)();
    CoUninitialize();
    return 0;
  }, &task, 0, nullptr);
  if (thread == nullptr) return HRESULT_FROM_WIN32(GetLastError());
  Waits waits;
  WaitForSingleObject(thread, INFINITE);
  CloseHandle(thread);
  return task.result;
}

class Speech : public File {
 public:
  explicit Speech(std::string text) : text_(std::move(text)), list_(true) {}
  Speech() = default;

  int64_t Read(void* data, uint64_t size, int64_t) override {
    Lock lock(&lock_);
    const uint64_t part = std::min<uint64_t>(size, text_.size() - at_);
    memcpy(data, text_.data() + at_, part);
    at_ += part;
    return static_cast<int64_t>(part);
  }

  int64_t Write(const void* data, uint64_t size, int64_t) override {
    if (list_) return -kEINVAL;
    const std::string all(static_cast<const char*>(data), size);
    std::vector<std::string> words;
    size_t at = 0;
    for (size_t end; words.size() < 3 && (end = all.find('\0', at)) != std::string::npos; at = end + 1) {
      words.push_back(all.substr(at, end - at));
    }
    if (words.size() < 3) return -kEINVAL;
    const double speed = strtod(words[1].c_str(), nullptr) / 100, pitch = strtod(words[2].c_str(), nullptr) / 100;
    if (!(speed > 0) || !(pitch > 0)) return -kEINVAL;
    std::string sound;
    const HRESULT e = Aside([&] { return Say(words[0], speed, pitch, all.substr(at), &sound); });
    if (FAILED(e)) {
      Log("the voice %s does not speak: %08lx", words[0].c_str(), e);
      return -kEIO;
    }
    Lock lock(&lock_);
    text_ = std::move(sound);
    at_ = 0;
    return static_cast<int64_t>(size);
  }

  int64_t GetStat(Stat* out) override {
    *out = {};
    out->ino = 10;
    out->nlink = 1;
    out->mode = 0020666;
    out->rdev = 0x0A00 | 208;
    out->blksize = 4096;
    return 0;
  }

 private:
  SRWLOCK lock_ = SRWLOCK_INIT;
  std::string text_;
  uint64_t at_ = 0;
  const bool list_ = false;
};

}  // namespace

FileRef NewSpeech(bool list) {
  if (!list) return std::make_shared<Speech>();
  std::vector<Voice> voices;
  const HRESULT e = Aside([&] { return List(&voices); });
  if (FAILED(e)) Log("Windows does not tell its voices: %08lx", e);
  std::string lines;
  for (const Voice& v : voices) lines += v.id + '\t' + v.name + '\t' + v.language + '\t' + v.gender + '\n';
  return std::make_shared<Speech>(lines);
}
