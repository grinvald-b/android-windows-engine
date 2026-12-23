// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// /dev/engine/sound: what the app plays, as floats for left and right, 48000 of
// each in a second.  Writing waits until Windows has room.  When there is no
// loudspeaker, or another one is chosen, writing fails and the app opens it anew.
#include "engine.h"

#include <initguid.h>
#include <audioclient.h>
#include <mmdeviceapi.h>

#include <algorithm>

namespace {

constexpr uint32_t kRate = 48000, kFrame = 8;

template <typename T>
void Release(T** one) {
  if (*one) (*one)->Release();
  *one = nullptr;
}

class Loudspeaker : public File {
 public:
  ~Loudspeaker() override {
    if (client_) client_->Stop();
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
        if (WaitForSingleObject(room_, 1000) != WAIT_OBJECT_0) return -kEIO;
        continue;
      }
      BYTE* to = nullptr;
      if (FAILED(render_->GetBuffer(part, &to))) return -kEIO;
      memcpy(to, from, part * kFrame);
      if (FAILED(render_->ReleaseBuffer(part, 0))) return -kEIO;
      from += part * kFrame;
      left -= part;
    }
    return static_cast<int64_t>(size);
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
  LPWSTR name_ = nullptr;
  HANDLE room_ = nullptr;
  UINT32 size_ = 0;
  uint32_t writes_ = 0;
  bool playing_ = false;
};

}  // namespace

FileRef NewSound() {
  auto file = std::make_shared<Loudspeaker>();
  return file->Start() ? file : nullptr;
}
