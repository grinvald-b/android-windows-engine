// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// The secrets that apps keep in AndroidKeyStore, for framework/java/engine/Keys.java: Windows
// closes them (DPAPI) so that only the person's own account of Windows opens them again, and
// the name of the app is a part of that.  An app in a box does not say which app it is: the
// process outside knows, and opens nothing for it that another one closed.
//
// This keeps them from other accounts, from whoever has a copy of the disk, and from other
// apps.  It does not keep them from other programs of the same person, whom Windows trusts.
#include "engine.h"

#include <dpapi.h>

namespace {

bool FromHex(const std::string& hex, std::string* out) {
  const auto digit = [](char c) { return c >= '0' && c <= '9' ? c - '0' : c >= 'a' && c <= 'f' ? c - 'a' + 10 : -1; };
  if (hex.empty() || hex.size() % 2) return false;
  for (size_t i = 0; i < hex.size(); i += 2) {
    const int high = digit(hex[i]), low = digit(hex[i + 1]);
    if (high < 0 || low < 0) return false;
    *out += static_cast<char>(high << 4 | low);
  }
  return true;
}

DATA_BLOB Blob(const std::string& s) {
  return {static_cast<DWORD>(s.size()), reinterpret_cast<BYTE*>(const_cast<char*>(s.data()))};
}

}  // namespace

// words: "seal" or "unseal", the app, and the bytes as hexadecimal digits.  So is the answer.
// EPERM: Windows can never open this here; it belongs to another account, computer or app, or is not whole.
int64_t Seal(const std::vector<std::string>& words, std::string* answer) {
  std::string from;
  if (words.size() != 3 || words[1].empty() || !FromHex(words[2], &from)) return -kEINVAL;
  const std::string who = "android-windows-engine: a key of " + words[1];
  DATA_BLOB in = Blob(from), more = Blob(who), out = {};
  const BOOL done = words[0] == "seal"
                        ? CryptProtectData(&in, L"Android", &more, nullptr, nullptr, CRYPTPROTECT_UI_FORBIDDEN, &out)
                        : CryptUnprotectData(&in, nullptr, &more, nullptr, nullptr, CRYPTPROTECT_UI_FORBIDDEN, &out);
  const DWORD error = GetLastError();
  SecureZeroMemory(from.data(), from.size());
  if (!done) {
    Log("Windows does not %s a key of %s: error %lu", words[0].c_str(), words[1].c_str(), error);
    const bool never = error == ERROR_INVALID_DATA || error == static_cast<DWORD>(NTE_BAD_KEY_STATE) || error == static_cast<DWORD>(NTE_BAD_DATA);
    return words[0] != "seal" && never ? -kEPERM : -kEIO;
  }
  answer->clear();
  for (DWORD i = 0; i < out.cbData; i++) {
    *answer += "0123456789abcdef"[out.pbData[i] >> 4];
    *answer += "0123456789abcdef"[out.pbData[i] & 15];
  }
  SecureZeroMemory(out.pbData, out.cbData);
  LocalFree(out.pbData);
  return 0;
}
