// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// Questions to Windows whose answers come later (WinRT).
#pragma once
#include "engine.h"

#include <asyncinfo.h>
#include <inspectable.h>
#include <roapi.h>
#include <winstring.h>

#include <atomic>

// Lets go of it at the end.
template <typename T>
struct Held {
  T* one = nullptr;
  Held() = default;
  Held(const Held&) = delete;
  ~Held() {
    if (one) one->Release();
  }
  T* operator->() const { return one; }
};

// An operation whose result is a number.
struct NumberLater : IInspectable {
  virtual HRESULT STDMETHODCALLTYPE put_Completed(void* handler) = 0;
  virtual HRESULT STDMETHODCALLTYPE get_Completed(void** handler) = 0;
  virtual HRESULT STDMETHODCALLTYPE GetResults(int32_t* result) = 0;
};

struct Name {
  HSTRING text = nullptr;
  HSTRING_HEADER room;
  explicit Name(const wchar_t* name) { WindowsCreateStringReference(name, static_cast<UINT32>(wcslen(name)), &room, &text); }
};

// Until Windows is done with it, or `stop` says that nobody waits for it any more.  Windows of this thread go on living.
inline HRESULT Finish(IUnknown* operation, DWORD most, const std::atomic<bool>* stop = nullptr) {
  static constexpr IID kAsync = {0x00000036, 0, 0, {0xc0, 0, 0, 0, 0, 0, 0, 0x46}};
  Held<IAsyncInfo> info;
  HRESULT hr = operation->QueryInterface(kAsync, reinterpret_cast<void**>(&info.one));
  if (FAILED(hr)) return hr;
  AsyncStatus status = static_cast<AsyncStatus>(0);  // started
  for (const ULONGLONG start = GetTickCount64(); SUCCEEDED(hr = info->get_Status(&status)) && static_cast<int>(status) == 0;) {
    if ((stop && *stop) || GetTickCount64() - start > most) {
      info->Cancel();
      return HRESULT_FROM_WIN32(WAIT_TIMEOUT);
    }
    MSG message;
    while (PeekMessageW(&message, nullptr, 0, 0, PM_REMOVE)) DispatchMessageW(&message);
    Sleep(50);
  }
  if (FAILED(hr) || static_cast<int>(status) == 1) return hr;  // done
  HRESULT why = E_FAIL;
  info->get_ErrorCode(&why);
  return FAILED(why) ? why : E_ABORT;
}
