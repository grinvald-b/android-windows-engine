// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// The cameras of Windows, for framework/java/engine/Cameras.java.
//
// /dev/engine/cameras: one line for each, "1920x1080 1280x720 640x480\tits name".
//
// /dev/engine/cameras-there: not empty if there is any.  Every app looks here when it
// starts, so no camera is opened for it and Media Foundation is not loaded.
//
// /dev/engine/camera-<n>-<width>x<height>: each read gives the next picture, as
// NV12 with all 256 levels, whatever the camera itself makes.  Windows shows that
// the camera is in use from the first read until this is closed.  Reading fails
// with EACCES when Windows keeps the camera from the program, EBUSY when another
// program has it and ENODEV when it is not there any more.
//
// An app in a box (box.cc) gets all of this from the process outside, which looks first
// whether the person let the app use the camera.
//
// ANDROID_RUN_CAMERA names a file that takes the place of the cameras, for tests:
// a line "NV12 640 480" and then pictures, which are shown over and over.  A film
// (.mp4) goes the way of a real camera instead: Media Foundation reads and unpacks it.
#include "engine.h"

#include <cfgmgr32.h>
#include <initguid.h>
#include <mfapi.h>
#include <mfidl.h>
#include <mferror.h>
#include <mfreadwrite.h>

#include <algorithm>
#include <chrono>
#include <condition_variable>
#include <mutex>
#include <tuple>
#include <vector>

namespace {

template <typename T>
void Release(T** one) {
  if (*one) (*one)->Release();
  *one = nullptr;
}

// Editions of Windows without media do not have these libraries.
struct MediaFoundation {
  decltype(&MFStartup) start = nullptr;
  decltype(&MFCreateAttributes) attributes = nullptr;
  decltype(&MFCreateMediaType) type = nullptr;
  decltype(&MFEnumDeviceSources) devices = nullptr;
  decltype(&MFCreateSourceReaderFromMediaSource) reader = nullptr;
  decltype(&MFCreateSourceReaderFromURL) film = nullptr;
  bool good = false;
};

const MediaFoundation& Media() {
  static const MediaFoundation all = [] {
    MediaFoundation m;
    const auto find = [](const wchar_t* library, const char* name, auto* to) {
      const HMODULE module = LoadLibraryExW(library, nullptr, LOAD_LIBRARY_SEARCH_SYSTEM32);
      *to = module ? reinterpret_cast<std::remove_pointer_t<decltype(to)>>(
                         reinterpret_cast<void*>(GetProcAddress(module, name)))
                   : nullptr;
      return *to != nullptr;
    };
    // (The camera is used by several threads; none of them must keep COM alive for the others.)
    CO_MTA_USAGE_COOKIE cookie;
    CoIncrementMTAUsage(&cookie);
    m.good = find(L"mfplat.dll", "MFStartup", &m.start) && find(L"mfplat.dll", "MFCreateAttributes", &m.attributes) &&
             find(L"mfplat.dll", "MFCreateMediaType", &m.type) && find(L"mf.dll", "MFEnumDeviceSources", &m.devices) &&
             find(L"mfreadwrite.dll", "MFCreateSourceReaderFromMediaSource", &m.reader) &&
             find(L"mfreadwrite.dll", "MFCreateSourceReaderFromURL", &m.film) &&
             SUCCEEDED(m.start(MF_VERSION, MFSTARTUP_LITE));
    if (!m.good) Log("no cameras: this Windows has no Media Foundation");
    return m;
  }();
  return all;
}

struct Size {
  uint32_t width, height;
  uint64_t area() const { return static_cast<uint64_t>(width) * height; }
};

struct Kind {  // of picture that a camera can make
  DWORD index;
  Size size;
  double rate;
  bool packed;  // it must be unpacked first
};

struct TestCamera {
  std::wstring path;
  bool film = false;
  Size size = {};
  uint64_t start = 0;  // of the first picture
};

// The camera of tests; without a path if there is none.
const TestCamera& Test() {
  static const TestCamera test = [] {
    TestCamera t;
    wchar_t path[MAX_PATH];
    const DWORD length = GetEnvironmentVariableW(L"ANDROID_RUN_CAMERA", path, MAX_PATH);
    if (length == 0 || length >= MAX_PATH) return t;
    if (length > 4 && _wcsicmp(path + length - 4, L".mp4") == 0) {
      t.path = path;
      t.film = true;
      return t;
    }
    const HANDLE file = CreateFileW(path, GENERIC_READ, FILE_SHARE_READ, nullptr, OPEN_EXISTING, 0, nullptr);
    char line[64] = {};
    DWORD got = 0;
    unsigned width = 0, height = 0;
    if (file != INVALID_HANDLE_VALUE) {
      ReadFile(file, line, sizeof line - 1, &got, nullptr);
      CloseHandle(file);
    }
    const char* end = strchr(line, '\n');
    if (!end || sscanf(line, "NV12 %u %u", &width, &height) != 2 || width < 16 || height < 16 || width > 8192 ||
        height > 8192 || width % 2 || height % 2) {
      Log("ANDROID_RUN_CAMERA is not a file of pictures");
      return t;
    }
    t.path = path;
    t.size = {width, height};
    t.start = static_cast<uint64_t>(end + 1 - line);
    return t;
  }();
  return test;
}

int ErrorOf(HRESULT result) {
  switch (static_cast<uint32_t>(result)) {
    case 0x80070005: return kEACCES;  // the person switched it off for programs
    case 0xC00D3704:                  // MF_E_HW_MFT_FAILED_START_STREAMING
    case 0xC00D3EA3:                  // MF_E_VIDEO_RECORDING_DEVICE_PREEMPTED
    case 0x80070020:                  // in use by another process
    case 0x800700AA: return kEBUSY;
    case 0xC00D3EA2:                  // MF_E_VIDEO_RECORDING_DEVICE_INVALIDATED
    case 0x8007001F:
    case 0x80070015:
    case 0x80070490: return kENODEV;
    default: return kEIO;
  }
}

std::string Utf8(const wchar_t* w) {
  std::string s(WideCharToMultiByte(CP_UTF8, 0, w, -1, nullptr, 0, nullptr, nullptr), 0);
  WideCharToMultiByte(CP_UTF8, 0, w, -1, s.data(), static_cast<int>(s.size()), nullptr, nullptr);
  if (!s.empty()) s.pop_back();  // the zero
  return s;
}

// All cameras, as Windows lists them.
std::vector<IMFActivate*> Devices() {
  std::vector<IMFActivate*> all;
  if (!Media().good) return all;
  IMFAttributes* wanted = nullptr;
  if (FAILED(Media().attributes(&wanted, 1))) return all;
  wanted->SetGUID(MF_DEVSOURCE_ATTRIBUTE_SOURCE_TYPE, MF_DEVSOURCE_ATTRIBUTE_SOURCE_TYPE_VIDCAP_GUID);
  IMFActivate** found = nullptr;
  UINT32 count = 0;
  const HRESULT result = Media().devices(wanted, &found, &count);
  if (FAILED(result)) Log("the cameras are not listed: %08lx", static_cast<unsigned long>(result));
  for (UINT32 i = 0; SUCCEEDED(result) && i < count; i++) all.push_back(found[i]);
  if (SUCCEEDED(result)) CoTaskMemFree(found);
  Release(&wanted);
  return all;
}

std::vector<Kind> KindsOf(IMFSourceReader* reader) {
  std::vector<Kind> kinds;
  for (DWORD i = 0;; i++) {
    IMFMediaType* type = nullptr;
    if (FAILED(reader->GetNativeMediaType(MF_SOURCE_READER_FIRST_VIDEO_STREAM, i, &type))) break;
    UINT32 width = 0, height = 0, top = 0, bottom = 0;
    GUID format = {};
    MFGetAttributeSize(type, MF_MT_FRAME_SIZE, &width, &height);
    MFGetAttributeRatio(type, MF_MT_FRAME_RATE, &top, &bottom);
    type->GetGUID(MF_MT_SUBTYPE, &format);
    // (NV12 has a colour for every second dot.)
    if (width >= 16 && height >= 16 && width % 2 == 0 && height % 2 == 0) {
      kinds.push_back({i, {width, height}, bottom ? static_cast<double>(top) / bottom : 0,
                       format == MFVideoFormat_MJPG || format == MFVideoFormat_H264});
    }
    Release(&type);
  }
  return kinds;
}

// Without a device: of the film of a test.
HRESULT OpenReader(IMFActivate* device, IMFMediaSource** source, IMFSourceReader** reader) {
  HRESULT result = device ? device->ActivateObject(__uuidof(IMFMediaSource), reinterpret_cast<void**>(source)) : S_OK;
  if (FAILED(result)) return result;
  IMFAttributes* how = nullptr;
  result = Media().attributes(&how, 1);
  // It unpacks and changes pictures to the kind that we ask for.
  if (SUCCEEDED(result)) result = how->SetUINT32(MF_SOURCE_READER_ENABLE_ADVANCED_VIDEO_PROCESSING, TRUE);
  if (SUCCEEDED(result)) result = device ? Media().reader(*source, how, reader) : Media().film(Test().path.c_str(), how, reader);
  Release(&how);
  return result;
}

void CloseReader(IMFMediaSource** source, IMFSourceReader** reader) {
  Release(reader);
  if (*source) (*source)->Shutdown();
  Release(source);
}

std::string ListCameras() {
  if (Test().film) {
    if (!Media().good) return "";
    IMFMediaSource* source = nullptr;
    IMFSourceReader* reader = nullptr;
    const HRESULT result = OpenReader(nullptr, &source, &reader);
    std::string line;
    if (FAILED(result)) Log("the film of the test: %08lx", static_cast<unsigned long>(result));
    else for (const Kind& kind : KindsOf(reader)) line += std::to_string(kind.size.width) + "x" + std::to_string(kind.size.height) + " ";
    CloseReader(&source, &reader);
    return line.empty() ? "" : line + "\tTest film\n";
  }
  if (!Test().path.empty()) {
    char line[64];
    snprintf(line, sizeof line, "%ux%u\tTest camera\n", Test().size.width, Test().size.height);
    return line;
  }
  std::string all;
  for (IMFActivate* device : Devices()) {
    WCHAR* name = nullptr;
    UINT32 length = 0;
    device->GetAllocatedString(MF_DEVSOURCE_ATTRIBUTE_FRIENDLY_NAME, &name, &length);
    IMFMediaSource* source = nullptr;
    IMFSourceReader* reader = nullptr;
    const HRESULT result = OpenReader(device, &source, &reader);
    std::vector<Size> sizes;
    if (SUCCEEDED(result)) {
      for (const Kind& kind : KindsOf(reader)) {
        if (std::none_of(sizes.begin(), sizes.end(), [&](const Size& s) {
              return s.width == kind.size.width && s.height == kind.size.height;
            })) sizes.push_back(kind.size);
      }
    } else {
      Log("a camera does not say what it can do: %08lx", static_cast<unsigned long>(result));
    }
    CloseReader(&source, &reader);
    device->ShutdownObject();
    std::sort(sizes.begin(), sizes.end(), [](const Size& a, const Size& b) { return a.area() > b.area(); });
    // (The line stays also without sizes: the numbers of the others must not change.)
    for (size_t i = 0; i < sizes.size(); i++) {
      all += (i ? " " : "") + std::to_string(sizes[i].width) + "x" + std::to_string(sizes[i].height);
    }
    std::string said = name ? Utf8(name) : "Camera";
    std::replace_if(said.begin(), said.end(), [](char c) { return static_cast<unsigned char>(c) < 32; }, ' ');
    all += "\t" + said + "\n";
    CoTaskMemFree(name);
    device->Release();
  }
  return all;
}

std::string AnyCamera() {
  if (!Test().path.empty()) return "1\n";
  GUID cameras = {0xe5323777, 0xf976, 0x4f5b, {0x9b, 0x55, 0xb9, 0x46, 0x99, 0xc4, 0x6e, 0x44}};  // KSCATEGORY_VIDEO_CAMERA
  ULONG size = 0;  // of a list of names; an empty one has only its end
  if (CM_Get_Device_Interface_List_SizeW(&size, &cameras, nullptr, CM_GET_DEVICE_INTERFACE_LIST_PRESENT) != CR_SUCCESS) return "";
  return size > 1 ? "1\n" : "";
}

// Cuts the middle of a picture in the wanted shape and brings it to the wanted size.
void Fit(const uint8_t* from, uint32_t stride, uint32_t rows, Size is, uint8_t* to, Size wanted) {
  uint32_t width = is.width, height = is.height;
  if (static_cast<uint64_t>(width) * wanted.height > static_cast<uint64_t>(height) * wanted.width) {
    width = static_cast<uint32_t>(static_cast<uint64_t>(height) * wanted.width / wanted.height) & ~1u;
  } else {
    height = static_cast<uint32_t>(static_cast<uint64_t>(width) * wanted.height / wanted.width) & ~1u;
  }
  const uint32_t left = (is.width - width) / 2 & ~1u, top = (is.height - height) / 2 & ~1u;
  for (int plane = 0; plane < 2; plane++) {  // luminance; then colour, two values for each dot
    const uint32_t step = plane + 1, w = width / step, h = height / step;
    const uint32_t to_w = wanted.width / step, to_h = wanted.height / step;
    const uint8_t* start = from + (plane ? static_cast<uint64_t>(stride) * rows : 0) +
                           static_cast<uint64_t>(stride) * (top / step) + left;
    for (uint32_t y = 0; y < to_h; y++) {
      if (w == to_w && h == to_h) {
        memcpy(to, start + static_cast<uint64_t>(stride) * y, wanted.width);
        to += wanted.width;
        continue;
      }
      const uint32_t at_y = static_cast<uint32_t>((2ull * y + 1) * h * 128 / to_h);  // 256ths, from the middle of a dot
      const uint32_t y0 = at_y < 128 ? 0 : std::min((at_y - 128) >> 8, h - 1), y1 = std::min(y0 + 1, h - 1);
      const uint32_t part_y = at_y < 128 ? 0 : (at_y - 128) & 255;
      const uint8_t *a = start + static_cast<uint64_t>(stride) * y0, *b = start + static_cast<uint64_t>(stride) * y1;
      for (uint32_t x = 0; x < to_w; x++) {
        const uint32_t at_x = static_cast<uint32_t>((2ull * x + 1) * w * 128 / to_w);
        const uint32_t x0 = at_x < 128 ? 0 : std::min((at_x - 128) >> 8, w - 1), x1 = std::min(x0 + 1, w - 1);
        const uint32_t part_x = at_x < 128 ? 0 : (at_x - 128) & 255;
        for (uint32_t c = 0; c < step; c++) {
          const uint32_t above = a[x0 * step + c] * (256 - part_x) + a[x1 * step + c] * part_x;
          const uint32_t below = b[x0 * step + c] * (256 - part_x) + b[x1 * step + c] * part_x;
          *to++ = static_cast<uint8_t>((above * (256 - part_y) + below * part_y + 32768) >> 16);
        }
      }
    }
  }
}

// From the levels of television (16 to 235, colour to 240) to all of them.
void AllLevels(uint8_t* picture, Size size) {
  static const auto tables = [] {
    struct { uint8_t light[256], colour[256]; } t;
    for (int i = 0; i < 256; i++) {
      t.light[i] = static_cast<uint8_t>(std::clamp((i - 16) * 255 + 109, 0, 255 * 219) / 219);
      t.colour[i] = static_cast<uint8_t>(std::clamp(((i - 128) * 255 + 128 * 224 + 112) / 224, 0, 255));
    }
    return t;
  }();
  const uint64_t light = size.area();
  for (uint64_t i = 0; i < light; i++) picture[i] = tables.light[picture[i]];
  for (uint64_t i = light; i < light * 3 / 2; i++) picture[i] = tables.colour[picture[i]];
}

// What the thread that has the camera shares with who reads.
struct Shared {
  explicit Shared(Size s) : size(s) {}
  const Size size;
  std::mutex lock;
  std::condition_variable changed;
  std::vector<uint8_t> picture;
  uint64_t number = 0;  // of the newest picture
  int error = 0;
  bool stop = false;
};

class Camera {
 public:
  Camera(std::shared_ptr<Shared> shared, uint32_t index) : shared_(std::move(shared)), index_(index) {}

  void Run() {
    const int error = Boxed() ? Borrow() : Test().path.empty() || Test().film ? Film() : Play();
    std::lock_guard<std::mutex> hold(shared_->lock);
    shared_->error = error;
    shared_->changed.notify_all();
  }

 private:
  // Whether to go on.
  bool Give(std::vector<uint8_t>* picture) {
    std::lock_guard<std::mutex> hold(shared_->lock);
    if (shared_->stop) return false;
    shared_->picture.swap(*picture);
    shared_->number++;
    shared_->changed.notify_all();
    return true;
  }

  // From the process outside: before each picture 0, or instead of it an error.
  int Borrow() {
    const HANDLE pipe = CallOutside({"camera", "-" + std::to_string(index_) + "-" + std::to_string(shared_->size.width) + "x" +
                                                   std::to_string(shared_->size.height)});
    if (pipe == INVALID_HANDLE_VALUE) return kEIO;
    std::vector<uint8_t> picture;
    int32_t error = kEIO;
    while (true) {
      picture.resize(shared_->size.area() * 3 / 2);
      if (!ReadAll(pipe, &error, sizeof error)) error = kEIO;
      if (error || !ReadAll(pipe, picture.data(), picture.size())) break;
      if (Give(&picture)) continue;
      // Enough.  The other side ends the connection when the camera is free again.
      const char enough = 0;
      if (WriteAll(pipe, &enough, 1)) while (ReadAll(pipe, picture.data(), 1)) {}
      break;
    }
    CloseHandle(pipe);
    return error;
  }

  int Play() {
    const TestCamera& test = Test();
    const HANDLE file = CreateFileW(test.path.c_str(), GENERIC_READ, FILE_SHARE_READ, nullptr, OPEN_EXISTING, 0, nullptr);
    if (file == INVALID_HANDLE_VALUE) return kENODEV;
    LARGE_INTEGER length = {};
    GetFileSizeEx(file, &length);
    const uint64_t one = test.size.area() * 3 / 2;
    const uint64_t count = length.QuadPart > static_cast<int64_t>(test.start) ? (length.QuadPart - test.start) / one : 0;
    int error = count ? 0 : kEIO;
    std::vector<uint8_t> picture(one), fitted;
    const ULONGLONG start = GetTickCount64();
    for (uint64_t i = 0; !error; i++) {
      LARGE_INTEGER at;
      at.QuadPart = static_cast<int64_t>(test.start + i % count * one);
      DWORD got = 0;
      if (!SetFilePointerEx(file, at, nullptr, FILE_BEGIN) ||
          !ReadFile(file, picture.data(), static_cast<DWORD>(one), &got, nullptr) || got != one) {
        error = kEIO;
        break;
      }
      fitted.resize(shared_->size.area() * 3 / 2);
      Fit(picture.data(), test.size.width, test.size.height, test.size, fitted.data(), shared_->size);
      if (!Give(&fitted)) break;
      const ULONGLONG next = start + (i + 1) * 1000 / 30, now = GetTickCount64();
      if (next > now) Sleep(static_cast<DWORD>(next - now));
    }
    CloseHandle(file);
    return error;
  }

  int Film() {
    if (Test().film) {
      const HRESULT result = Media().good ? Film(nullptr) : E_NOTIMPL;
      if (FAILED(result)) Log("the film stopped: %08lx", static_cast<unsigned long>(result));
      return FAILED(result) ? ErrorOf(result) : 0;
    }
    std::vector<IMFActivate*> devices = Devices();
    int error = kENODEV;
    if (index_ < devices.size()) {
      const HRESULT result = Film(devices[index_]);
      if (FAILED(result)) Log("the camera stopped: %08lx", static_cast<unsigned long>(result));
      error = FAILED(result) ? ErrorOf(result) : 0;
      if (error == kEACCES) ShellTellsBlocked("webcam");
      devices[index_]->ShutdownObject();
    }
    for (IMFActivate* device : devices) device->Release();
    return error;
  }

  HRESULT Film(IMFActivate* device) {
    IMFMediaSource* source = nullptr;
    IMFSourceReader* reader = nullptr;
    HRESULT result = OpenReader(device, &source, &reader);
    if (SUCCEEDED(result)) result = Choose(reader);
    Size size = {};
    bool television = true;
    if (SUCCEEDED(result)) result = Look(reader, &size, &television);
    std::vector<uint8_t> fitted;
    ULONGLONG start = GetTickCount64();
    while (SUCCEEDED(result)) {
      DWORD flags = 0;
      LONGLONG at = 0;  // in 100 ns
      IMFSample* sample = nullptr;
      result = reader->ReadSample(MF_SOURCE_READER_FIRST_VIDEO_STREAM, 0, nullptr, &flags, &at, &sample);
      if (SUCCEEDED(result) && !device) {  // a film does not wait for the time to pass, and begins again
        const ULONGLONG due = start + at / 10000, now = GetTickCount64();
        if (sample && due > now) Sleep(static_cast<DWORD>(std::min<ULONGLONG>(due - now, 1000)));
        if (flags & MF_SOURCE_READERF_ENDOFSTREAM) {
          Release(&sample);
          PROPVARIANT first = {};
          first.vt = VT_I8;
          result = reader->SetCurrentPosition(GUID{}, first);
          start = GetTickCount64();
          continue;
        }
      }
      if (SUCCEEDED(result) && flags & MF_SOURCE_READERF_ENDOFSTREAM) result = MF_E_VIDEO_RECORDING_DEVICE_INVALIDATED;  // it is not there any more
      if (SUCCEEDED(result) && flags & MF_SOURCE_READERF_CURRENTMEDIATYPECHANGED) result = Look(reader, &size, &television);
      bool on = true;
      if (SUCCEEDED(result) && sample) {
        IMFMediaBuffer* buffer = nullptr;
        result = sample->ConvertToContiguousBuffer(&buffer);
        BYTE* data = nullptr;
        DWORD length = 0;
        if (SUCCEEDED(result)) result = buffer->Lock(&data, nullptr, &length);
        if (SUCCEEDED(result)) {
          // One row comes directly after the other; the picture may have more rows than are seen.
          const uint32_t rows = static_cast<uint32_t>(length * 2ull / 3 / size.width);
          if (rows >= size.height) {
            fitted.resize(shared_->size.area() * 3 / 2);
            Fit(data, size.width, rows, size, fitted.data(), shared_->size);
            if (television) AllLevels(fitted.data(), shared_->size);
          } else {
            Log("a picture of the camera is too small: %lu bytes", static_cast<unsigned long>(length));
            result = E_UNEXPECTED;
          }
          buffer->Unlock();
          if (SUCCEEDED(result)) on = Give(&fitted);
        }
        Release(&buffer);
      }
      Release(&sample);
      if (!on) break;
      std::lock_guard<std::mutex> hold(shared_->lock);
      if (shared_->stop) break;
    }
    CloseReader(&source, &reader);
    return result;
  }

  // The smallest kind of picture that is large enough and moves well.
  HRESULT Choose(IMFSourceReader* reader) {
    const std::vector<Kind> kinds = KindsOf(reader);
    const Kind* best = nullptr;
    const auto order = [this](const Kind& k) {
      const bool large = k.size.width >= shared_->size.width && k.size.height >= shared_->size.height;
      const int64_t area = static_cast<int64_t>(k.size.area());
      return std::make_tuple(!large, k.rate < 14, large ? area : -area, k.rate < 24, k.rate > 31, k.packed);
    };
    for (const Kind& kind : kinds) {
      if (!best || order(kind) < order(*best)) best = &kind;
    }
    if (!best) return MF_E_INVALIDMEDIATYPE;
    IMFMediaType *native = nullptr, *wanted = nullptr;
    HRESULT result = reader->GetNativeMediaType(MF_SOURCE_READER_FIRST_VIDEO_STREAM, best->index, &native);
    if (SUCCEEDED(result)) result = reader->SetCurrentMediaType(MF_SOURCE_READER_FIRST_VIDEO_STREAM, nullptr, native);
    if (SUCCEEDED(result)) result = Media().type(&wanted);
    if (SUCCEEDED(result)) result = wanted->SetGUID(MF_MT_MAJOR_TYPE, MFMediaType_Video);
    if (SUCCEEDED(result)) result = wanted->SetGUID(MF_MT_SUBTYPE, MFVideoFormat_NV12);
    if (SUCCEEDED(result)) result = reader->SetCurrentMediaType(MF_SOURCE_READER_FIRST_VIDEO_STREAM, nullptr, wanted);
    Log("the camera makes %ux%u, %d in a second, for %ux%u", best->size.width, best->size.height,
        static_cast<int>(best->rate + 0.5), shared_->size.width, shared_->size.height);
    Release(&native);
    Release(&wanted);
    return result;
  }

  static HRESULT Look(IMFSourceReader* reader, Size* size, bool* television) {
    IMFMediaType* type = nullptr;
    HRESULT result = reader->GetCurrentMediaType(MF_SOURCE_READER_FIRST_VIDEO_STREAM, &type);
    if (SUCCEEDED(result)) result = MFGetAttributeSize(type, MF_MT_FRAME_SIZE, &size->width, &size->height);
    // (When it is not said, it is as on television.)
    if (SUCCEEDED(result)) {
      *television = MFGetAttributeUINT32(type, MF_MT_VIDEO_NOMINAL_RANGE, MFNominalRange_16_235) != MFNominalRange_0_255;
    }
    if (SUCCEEDED(result) && (size->width < 16 || size->height < 16)) result = MF_E_INVALIDMEDIATYPE;
    Release(&type);
    return result;
  }

  const std::shared_ptr<Shared> shared_;
  const uint32_t index_;
};

// Null if there is no thread for it.
HANDLE Start(std::shared_ptr<Shared> shared, uint32_t index) {
  auto* camera = new Camera(std::move(shared), index);
  const HANDLE thread = CreateThread(nullptr, 0, [](void* p) -> DWORD {
    std::unique_ptr<Camera>(static_cast<Camera*>(p))->Run();
    return 0;
  }, camera, 0, nullptr);
  if (!thread) delete camera;
  return thread;
}

bool Understand(const std::string& name, uint32_t* index, Size* size) {
  return sscanf(name.c_str(), "-%u-%ux%u", index, &size->width, &size->height) == 3 && size->width >= 16 && size->height >= 16 &&
         size->width <= 8192 && size->height <= 8192 && size->width % 2 == 0 && size->height % 2 == 0;
}

class CameraFile : public File {
 public:
  CameraFile(uint32_t index, Size size) : index_(index), shared_(std::make_shared<Shared>(size)) {}

  ~CameraFile() override {
    if (!thread_) return;
    {
      std::lock_guard<std::mutex> hold(shared_->lock);
      shared_->stop = true;
    }
    // Who opens the camera after this must find it free.
    Waits waits;
    if (WaitForSingleObject(thread_, 1000) != WAIT_OBJECT_0) {
      if (Boxed()) CancelSynchronousIo(thread_);  // (it waits for a picture that does not come)
      if (WaitForSingleObject(thread_, 3000) != WAIT_OBJECT_0) Log("the camera does not stop");
    }
    CloseHandle(thread_);
  }

  int64_t Read(void* data, uint64_t size, int64_t) override {
    const uint64_t one = shared_->size.area() * 3 / 2;
    if (size < one) return -kEINVAL;
    if (!thread_) {
      thread_ = Start(shared_, index_);
      if (!thread_) return -kENOMEM;
    }
    bool came;
    {
      Waits waits;
      std::unique_lock<std::mutex> hold(shared_->lock);
      // (Some cameras need several seconds before the first picture.)
      came = shared_->changed.wait_for(hold, std::chrono::seconds(seen_ ? 5 : 15),
                                       [this] { return shared_->error || shared_->number > seen_; });
    }
    // (The memory of the program changes only while this thread does not count as waiting.)
    std::lock_guard<std::mutex> hold(shared_->lock);
    if (shared_->error) return -shared_->error;
    if (!came) {
      Log("the camera gives no pictures");
      return -kEIO;
    }
    seen_ = shared_->number;
    memcpy(data, shared_->picture.data(), one);
    return static_cast<int64_t>(one);
  }

  int64_t Write(const void*, uint64_t, int64_t) override { return -kEINVAL; }

  int64_t GetStat(Stat* out) override {
    *out = {};
    out->ino = 8;
    out->nlink = 1;
    out->mode = 0020444;
    out->rdev = 0x0A00 | 206;
    out->blksize = 4096;
    return 0;
  }

 private:
  const uint32_t index_;
  const std::shared_ptr<Shared> shared_;
  HANDLE thread_ = nullptr;
  uint64_t seen_ = 0;
};

class CameraList : public File {
 public:
  explicit CameraList(std::string text) : text_(std::move(text)) {}

  int64_t Read(void* data, uint64_t size, int64_t offset) override {
    const uint64_t at = std::min<uint64_t>(offset < 0 ? at_ : offset, text_.size());
    const uint64_t part = std::min<uint64_t>(size, text_.size() - at);
    memcpy(data, text_.data() + at, part);
    if (offset < 0) at_ = at + part;
    return static_cast<int64_t>(part);
  }

  int64_t Write(const void*, uint64_t, int64_t) override { return -kEINVAL; }

  int64_t GetStat(Stat* out) override {
    *out = {};
    out->ino = 9;
    out->nlink = 1;
    out->mode = 0020444;
    out->rdev = 0x0A00 | 207;
    out->blksize = 4096;
    return 0;
  }

 private:
  const std::string text_;
  uint64_t at_ = 0;
};

}  // namespace

FileRef NewCamera(const std::string& name) {
  if (name == "s") {
    Waits waits;  // (Windows may need seconds for it.)
    return std::make_shared<CameraList>(CameraLines(name));
  }
  if (name == "s-there") return std::make_shared<CameraList>(CameraLines(name));
  uint32_t index = 0;
  Size size = {};
  if (!Understand(name, &index, &size)) return nullptr;
  return std::make_shared<CameraFile>(index, size);
}

std::string CameraLines(const std::string& name) {
  if (!Boxed()) return name == "s" ? ListCameras() : name == "s-there" ? AnyCamera() : "";
  std::string answer;
  AskOutside({"cameras", name}, &answer);
  return answer;
}

void LendCamera(const std::string& name, HANDLE connection) {
  uint32_t index = 0;
  Size size = {};
  int32_t error = !Understand(name, &index, &size) ? kENODEV : !MayUse("camera") ? kEACCES : 0;
  if (error) {
    WriteAll(connection, &error, sizeof error);
    return;
  }
  const auto shared = std::make_shared<Shared>(size);
  const HANDLE thread = Start(shared, index);
  std::vector<uint8_t> picture;
  for (uint64_t seen = 0; thread;) {
    DWORD enough = 0;
    if (!PeekNamedPipe(connection, nullptr, 0, nullptr, &enough, nullptr) || enough) break;
    {
      std::unique_lock<std::mutex> hold(shared->lock);
      if (!shared->changed.wait_for(hold, std::chrono::milliseconds(200), [&] { return shared->error || shared->number > seen; })) continue;
      error = shared->error;
      seen = shared->number;
      if (!error) picture = shared->picture;
    }
    if (!WriteAll(connection, &error, sizeof error) || error || !WriteAll(connection, picture.data(), picture.size())) break;
  }
  if (!thread) return;
  {
    std::lock_guard<std::mutex> hold(shared->lock);
    shared->stop = true;
  }
  WaitForSingleObject(thread, INFINITE);
  CloseHandle(thread);
}
