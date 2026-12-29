// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// /dev/engine/sound: what the app plays, as floats for left and right, 48000 of
// each in a second.  Writing waits until Windows has room.  When there is no
// loudspeaker, or another one is chosen, writing fails and the app opens it anew.
// As with the sound cards of Linux, SNDCTL_DSP_GETODELAY says how many bytes of what
// was written nobody has heard yet.
//
// /dev/engine/microphone-<rate>-<channels>: what the microphone hears, as floats.
// Windows shows in the taskbar that it is in use, for as long as this is open.
#include "engine.h"

#include <initguid.h>
#include <audioclient.h>
#include <mmdeviceapi.h>

#include <algorithm>
#include <vector>

namespace {

constexpr uint32_t kRate = 48000, kFrame = 8;
constexpr uint64_t kUnheard = 0x80045017;  // SNDCTL_DSP_GETODELAY

template <typename T>
void Release(T** one) {
  if (*one) (*one)->Release();
  *one = nullptr;
}

class Loudspeaker : public File {
 public:
  ~Loudspeaker() override {
    if (client_) client_->Stop();
    Release(&clock_);
    Release(&render_);
    Release(&client_);
    Release(&devices_);
    if (name_) CoTaskMemFree(name_);
    if (room_) CloseHandle(room_);
  }

  bool Start() {
    // Threads of Android do not use COM for anything else.
    CoInitializeEx(nullptr, COINIT_MULTITHREADED);
    if (FAILED(CoCreateInstance(__uuidof(MMDeviceEnumerator), nullptr, CLSCTX_ALL, __uuidof(IMMDeviceEnumerator),
                                reinterpret_cast<void**>(&devices_)))) {
      return false;
    }
    IMMDevice* device = nullptr;
    if (FAILED(devices_->GetDefaultAudioEndpoint(eRender, eConsole, &device))) return false;
    device->GetId(&name_);
    HRESULT result = device->Activate(__uuidof(IAudioClient), CLSCTX_ALL, nullptr, reinterpret_cast<void**>(&client_));
    device->Release();
    if (FAILED(result)) return false;
    WAVEFORMATEX format = {};
    format.wFormatTag = WAVE_FORMAT_IEEE_FLOAT;
    format.nChannels = 2;
    format.nSamplesPerSec = kRate;
    format.wBitsPerSample = 32;
    format.nBlockAlign = kFrame;
    format.nAvgBytesPerSec = kRate * kFrame;
    result = client_->Initialize(AUDCLNT_SHAREMODE_SHARED,
                                 AUDCLNT_STREAMFLAGS_EVENTCALLBACK | AUDCLNT_STREAMFLAGS_AUTOCONVERTPCM |
                                     AUDCLNT_STREAMFLAGS_SRC_DEFAULT_QUALITY,
                                 400000, 0, &format, nullptr);  // 40 ms
    room_ = CreateEventW(nullptr, FALSE, FALSE, nullptr);
    if (SUCCEEDED(result)) result = client_->SetEventHandle(room_);
    if (SUCCEEDED(result)) result = client_->GetBufferSize(&size_);
    if (SUCCEEDED(result)) {
      result = client_->GetService(__uuidof(IAudioRenderClient), reinterpret_cast<void**>(&render_));
    }
    if (SUCCEEDED(result)) result = client_->GetService(__uuidof(IAudioClock), reinterpret_cast<void**>(&clock_));
    if (SUCCEEDED(result)) result = clock_->GetFrequency(&pace_);
    if (SUCCEEDED(result) && !pace_) result = E_UNEXPECTED;
    if (FAILED(result)) {
      Log("no sound: %08lx", static_cast<unsigned long>(result));
      return false;
    }
    return true;
  }

  int64_t Read(void*, uint64_t, int64_t) override { return -kEINVAL; }

  int64_t Write(const void* data, uint64_t size, int64_t) override {
    const uint8_t* from = static_cast<const uint8_t*>(data);
    uint32_t left = static_cast<uint32_t>(size / kFrame);
    if (++writes_ % 100 == 0 && Moved()) return -kEIO;
    while (left > 0) {
      UINT32 used = 0;
      if (FAILED(client_->GetCurrentPadding(&used))) return -kEIO;
      const uint32_t part = std::min(left, size_ - used);
      if (part == 0) {
        if (!playing_ && FAILED(client_->Start())) return -kEIO;
        playing_ = true;
        Waits waits;
        if (WaitForSingleObject(room_, 1000) != WAIT_OBJECT_0) return -kEIO;
        continue;
      }
      BYTE* to = nullptr;
      if (FAILED(render_->GetBuffer(part, &to))) return -kEIO;
      memcpy(to, from, part * kFrame);
      if (FAILED(render_->ReleaseBuffer(part, 0))) return -kEIO;
      written_ += part;
      from += part * kFrame;
      left -= part;
    }
    return static_cast<int64_t>(size);
  }

  int64_t Ioctl(uint64_t request, uint64_t argument) override {
    if (request != kUnheard) return -kENOTTY;
    // Windows tells which moment of the sound left the loudspeaker, and when that was.
    UINT64 at = 0, when = 0;
    if (FAILED(clock_->GetPosition(&at, &when))) return -kEIO;
    double heard = static_cast<double>(at) / static_cast<double>(pace_);
    if (playing_) {
      LARGE_INTEGER now, second;
      QueryPerformanceCounter(&now);
      QueryPerformanceFrequency(&second);
      const double since = static_cast<double>(now.QuadPart) / static_cast<double>(second.QuadPart) - static_cast<double>(when) / 1e7;
      if (since > 0) heard += since;
    }
    const double left = static_cast<double>(written_) - heard * kRate;
    return WriteGuest(argument, left > 0 ? static_cast<int32_t>(left) * static_cast<int32_t>(kFrame) : 0) ? 0 : -kEFAULT;
  }

  int64_t GetStat(Stat* out) override {
    *out = {};
    out->ino = 6;
    out->nlink = 1;
    out->mode = 0020666;
    out->rdev = 0x0A00 | 204;
    out->blksize = 4096;
    return 0;
  }

 private:
  // The person chose another loudspeaker.
  bool Moved() {
    IMMDevice* device = nullptr;
    LPWSTR name = nullptr;
    if (FAILED(devices_->GetDefaultAudioEndpoint(eRender, eConsole, &device))) return true;
    device->GetId(&name);
    device->Release();
    const bool moved = name && name_ && wcscmp(name, name_) != 0;
    if (name) CoTaskMemFree(name);
    return moved;
  }

  IMMDeviceEnumerator* devices_ = nullptr;
  IAudioClient* client_ = nullptr;
  IAudioRenderClient* render_ = nullptr;
  IAudioClock* clock_ = nullptr;
  UINT64 pace_ = 0;     // of its position, in a second
  uint64_t written_ = 0;  // frames
  LPWSTR name_ = nullptr;
  HANDLE room_ = nullptr;
  UINT32 size_ = 0;
  uint32_t writes_ = 0;
  bool playing_ = false;
};

class MicrophoneFile : public File {
 public:
  MicrophoneFile(uint32_t rate, uint32_t channels) : rate_(rate), frame_(channels * 4) {}

  ~MicrophoneFile() override {
    if (client_) client_->Stop();
    Release(&capture_);
    Release(&client_);
    if (some_) CloseHandle(some_);
  }

  bool Start() {
    CoInitializeEx(nullptr, COINIT_MULTITHREADED);
    IMMDeviceEnumerator* devices = nullptr;
    if (FAILED(CoCreateInstance(__uuidof(MMDeviceEnumerator), nullptr, CLSCTX_ALL, __uuidof(IMMDeviceEnumerator),
                                reinterpret_cast<void**>(&devices)))) {
      return false;
    }
    IMMDevice* device = nullptr;
    HRESULT result = devices->GetDefaultAudioEndpoint(eCapture, eConsole, &device);
    Release(&devices);
    if (FAILED(result)) return false;
    result = device->Activate(__uuidof(IAudioClient), CLSCTX_ALL, nullptr, reinterpret_cast<void**>(&client_));
    Release(&device);
    WAVEFORMATEX format = {};
    format.wFormatTag = WAVE_FORMAT_IEEE_FLOAT;
    format.nChannels = static_cast<WORD>(frame_ / 4);
    format.nSamplesPerSec = rate_;
    format.wBitsPerSample = 32;
    format.nBlockAlign = static_cast<WORD>(frame_);
    format.nAvgBytesPerSec = rate_ * frame_;
    some_ = CreateEventW(nullptr, FALSE, FALSE, nullptr);
    if (SUCCEEDED(result)) {
      result = client_->Initialize(AUDCLNT_SHAREMODE_SHARED,
                                   AUDCLNT_STREAMFLAGS_EVENTCALLBACK | AUDCLNT_STREAMFLAGS_AUTOCONVERTPCM |
                                       AUDCLNT_STREAMFLAGS_SRC_DEFAULT_QUALITY,
                                   1000000, 0, &format, nullptr);  // 100 ms
    }
    if (SUCCEEDED(result)) result = client_->SetEventHandle(some_);
    if (SUCCEEDED(result)) {
      result = client_->GetService(__uuidof(IAudioCaptureClient), reinterpret_cast<void**>(&capture_));
    }
    if (SUCCEEDED(result)) result = client_->Start();
    // (Windows' own switch for the microphone gives "access denied".)
    if (FAILED(result)) Log("no microphone: %08lx", static_cast<unsigned long>(result));
    if (result == E_ACCESSDENIED) ShellTellsBlocked("microphone");
    return SUCCEEDED(result);
  }

  int64_t Read(void* data, uint64_t size, int64_t) override {
    uint8_t* to = static_cast<uint8_t*>(data);
    uint64_t done = 0;
    size -= size % frame_;
    while (done < size) {
      if (at_ == rest_.size()) {
        BYTE* from = nullptr;
        UINT32 frames = 0;
        DWORD flags = 0;
        const HRESULT result = capture_->GetBuffer(&from, &frames, &flags, nullptr, nullptr);
        if (FAILED(result)) return -kEIO;
        if (result == AUDCLNT_S_BUFFER_EMPTY || frames == 0) {
          Waits waits;
          if (WaitForSingleObject(some_, 1000) != WAIT_OBJECT_0) return -kEIO;
          continue;
        }
        at_ = 0;
        if (flags & AUDCLNT_BUFFERFLAGS_SILENT) {
          rest_.assign(static_cast<size_t>(frames) * frame_, 0);
        } else {
          rest_.assign(from, from + static_cast<size_t>(frames) * frame_);
        }
        if (FAILED(capture_->ReleaseBuffer(frames))) return -kEIO;
      }
      const uint64_t part = std::min<uint64_t>(size - done, rest_.size() - at_);
      memcpy(to + done, rest_.data() + at_, part);
      at_ += part;
      done += part;
    }
    return static_cast<int64_t>(done);
  }

  int64_t Write(const void*, uint64_t, int64_t) override { return -kEINVAL; }

  int64_t GetStat(Stat* out) override {
    *out = {};
    out->ino = 7;
    out->nlink = 1;
    out->mode = 0020444;
    out->rdev = 0x0A00 | 205;
    out->blksize = 4096;
    return 0;
  }

 private:
  const uint32_t rate_, frame_;
  IAudioClient* client_ = nullptr;
  IAudioCaptureClient* capture_ = nullptr;
  HANDLE some_ = nullptr;
  std::vector<uint8_t> rest_;  // of the last packet
  size_t at_ = 0;
};

// In a box: the process outside listens, and sends what it hears.  First 0, or an error.
class LentMicrophone : public File {
 public:
  ~LentMicrophone() override {
    if (pipe_ != INVALID_HANDLE_VALUE) CloseHandle(pipe_);
  }

  int Start(const std::string& name) {
    pipe_ = CallOutside({"microphone", name});
    int32_t error = kEIO;
    if (pipe_ == INVALID_HANDLE_VALUE || !ReadAll(pipe_, &error, sizeof error)) return kEIO;
    return error;
  }

  int64_t Read(void* data, uint64_t size, int64_t) override {
    Waits waits;
    return ReadAll(pipe_, data, size) ? static_cast<int64_t>(size) : -kEIO;
  }

  int64_t Write(const void*, uint64_t, int64_t) override { return -kEINVAL; }

  int64_t GetStat(Stat* out) override {
    *out = {};
    out->ino = 7;
    out->nlink = 1;
    out->mode = 0020444;
    out->rdev = 0x0A00 | 205;
    out->blksize = 4096;
    return 0;
  }

 private:
  HANDLE pipe_ = INVALID_HANDLE_VALUE;
};

bool Understand(const std::string& name, unsigned* rate, unsigned* channels) {
  return sscanf(name.c_str(), "%u-%u", rate, channels) == 2 && *rate >= 4000 && *rate <= 384000 && *channels >= 1 && *channels <= 2;
}

}  // namespace

FileRef NewSound() {
  auto file = std::make_shared<Loudspeaker>();
  return file->Start() ? file : nullptr;
}

FileRef NewMicrophone(const std::string& name) {
  if (Boxed()) {
    auto lent = std::make_shared<LentMicrophone>();
    const int error = lent->Start(name);
    if (error) Log("no microphone from outside: error %d", error);
    return error ? nullptr : lent;
  }
  unsigned rate = 0, channels = 0;
  if (!Understand(name, &rate, &channels)) return nullptr;
  auto file = std::make_shared<MicrophoneFile>(rate, channels);
  return file->Start() ? file : nullptr;
}

// Outside of a box.  It ends when the app closes its side.
void LendMicrophone(const std::string& name, HANDLE connection) {
  unsigned rate = 0, channels = 0;
  int32_t error = !Understand(name, &rate, &channels) ? kEINVAL : !MayUse("microphone") ? kEACCES : 0;
  MicrophoneFile file(rate, channels);
  if (!error && !file.Start()) error = kENODEV;
  std::vector<uint8_t> part(static_cast<size_t>(rate / 100 * channels) * 4);
  if (!WriteAll(connection, &error, sizeof error) || error) return;
  while (file.Read(part.data(), part.size(), 0) == static_cast<int64_t>(part.size()) && WriteAll(connection, part.data(), part.size())) {
    // The person may take it back while the app listens.
    if (!MayUse("microphone")) return;
  }
}
