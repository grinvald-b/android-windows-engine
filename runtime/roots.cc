// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// What this computer trusts, Android's apps trust.  The root certificates of
// Windows go next to those that came with Android, so an internet filter or a
// workplace that reads secure pages works for the apps as for any browser.

#include "engine.h"

#include <wincrypt.h>

#include <stdio.h>

#include <algorithm>
#include <set>

namespace {

struct Root {
  std::string name;  // the first part of the file name: a hash of the subject
  std::string data;
};

bool Digest(ALG_ID algorithm, const BYTE* data, DWORD size, std::string* out) {
  BYTE hash[64];
  DWORD n = sizeof hash;
  if (!CryptHashCertificate(0, algorithm, 0, data, size, hash, &n)) return false;
  out->assign(reinterpret_cast<char*>(hash), n);
  return true;
}

// Whether Windows trusts it for web servers, and not only, say, for programs.
bool ForServers(PCCERT_CONTEXT c) {
  DWORD size = 0;
  if (!CertGetEnhancedKeyUsage(c, CERT_FIND_PROP_ONLY_ENHKEY_USAGE_FLAG, nullptr, &size)) {
    return GetLastError() == static_cast<DWORD>(CRYPT_E_NOT_FOUND);  // no limit is set
  }
  std::vector<uint64_t> space(size / 8 + 1);
  auto* usage = reinterpret_cast<CERT_ENHKEY_USAGE*>(space.data());
  if (!CertGetEnhancedKeyUsage(c, CERT_FIND_PROP_ONLY_ENHKEY_USAGE_FLAG, usage, &size)) return false;
  if (usage->cUsageIdentifier == 0) return GetLastError() == static_cast<DWORD>(CRYPT_E_NOT_FOUND);
  for (DWORD i = 0; i < usage->cUsageIdentifier; i++) {
    if (strcmp(usage->rgpszUsageIdentifier[i], szOID_PKIX_KP_SERVER_AUTH) == 0) return true;
  }
  return false;
}

std::vector<Root> WindowsRoots() {
  std::vector<Root> out;
  std::set<std::string> refused;
  std::string hash;
  if (HCERTSTORE store = CertOpenSystemStoreW(0, L"Disallowed")) {
    for (PCCERT_CONTEXT c = nullptr; (c = CertEnumCertificatesInStore(store, c)) != nullptr;) {
      if (Digest(CALG_SHA1, c->pbCertEncoded, c->cbCertEncoded, &hash)) refused.insert(hash);
    }
    CertCloseStore(store, 0);
  }
  HCERTSTORE store = CertOpenSystemStoreW(0, L"ROOT");
  if (store == nullptr) return out;
  std::set<std::string> seen;
  for (PCCERT_CONTEXT c = nullptr; (c = CertEnumCertificatesInStore(store, c)) != nullptr;) {
    if (!Digest(CALG_SHA1, c->pbCertEncoded, c->cbCertEncoded, &hash)) continue;
    if (refused.count(hash) || !seen.insert(hash).second || !ForServers(c)) continue;
    const CERT_NAME_BLOB& subject = c->pCertInfo->Subject;
    if (!Digest(CALG_MD5, subject.pbData, subject.cbData, &hash)) continue;
    uint32_t number;
    memcpy(&number, hash.data(), 4);
    char name[16];
    snprintf(name, sizeof name, "%08x", number);
    out.push_back({name, std::string(reinterpret_cast<char*>(c->pbCertEncoded), c->cbCertEncoded)});
  }
  CertCloseStore(store, 0);
  return out;
}

bool ReadAll(const std::string& path, std::string* out) {
  FileRef f;
  if (OpenPath(-100, path, 0, 0, &f) != 0) return false;
  out->clear();
  char part[4096];
  for (int64_t n; (n = f->Read(part, sizeof part, -1)) > 0;) out->append(part, n);
  return true;
}

}  // namespace

void AddWindowsRoots() {
  const std::string module = "/apex/com.android.conscrypt/", folder = module + "cacerts/", list = module + "windows-roots";
  const std::vector<Root> roots = WindowsRoots();
  std::string all, sum = "1";  // the number of this form of the list
  for (const Root& r : roots) all += r.data;
  Digest(CALG_SHA1, reinterpret_cast<const BYTE*>(all.data()), static_cast<DWORD>(all.size()), &all);
  for (unsigned char c : all) {
    char two[3];
    snprintf(two, sizeof two, "%02x", c);
    sum += two;
  }
  HANDLE one = CreateMutexW(nullptr, FALSE, L"Local\\android-run roots");
  WaitForSingleObject(one, 10000);
  std::string before;
  ReadAll(list, &before);
  if (before.compare(0, before.find('\n'), sum) != 0) {
    // Apps that are open read the folder meanwhile.  So what is still trusted is there at every moment, in one file or in
    // another: the new files come first, and of the old ones those that nobody needs go at the end.
    Stat s;
    const auto there = [&](const std::string& name) { return StatPath(-100, folder + name, true, &s) == 0; };
    std::vector<std::string> old;  // (without those that were only planned: a new file may get such a name)
    for (size_t at = before.find('\n'); at != std::string::npos && at + 1 < before.size();) {
      const size_t end = before.find('\n', at + 1);
      if (end == std::string::npos) break;
      const std::string name = before.substr(at + 1, end - at - 1);
      if (there(name) && std::find(old.begin(), old.end(), name) == old.end()) old.push_back(name);
      at = end;
    }
    std::multiset<std::string> wanted;
    for (const Root& r : roots) wanted.insert(r.name + r.data);
    std::set<std::string> stay;
    for (const std::string& name : old) {
      const std::string first = name.substr(0, 8);
      std::string data;
      if (!ReadAll(folder + name, &data)) continue;
      const auto found = wanted.find(first + data);
      if (found != wanted.end()) {
        wanted.erase(found);
        stay.insert(name);
      }
    }
    std::vector<std::string> now(stay.begin(), stay.end()), added;
    bool good = true;
    const auto list_is = [&](const std::string& first, const std::vector<std::string>& names) {
      std::string text = first + "\n";
      for (const std::string& name : names) text += name + "\n";
      return Replace(list, text);
    };
    std::set<std::string> taken;
    for (const std::string& one : wanted) {
      int n = 0;  // Android reads name.0, name.1 and so on, until one is missing
      std::string name;
      do name = one.substr(0, 8) + "." + std::to_string(n++); while (there(name) || taken.count(name));
      taken.insert(name);
      added.push_back(name);
    }
    // (In the list before they are there: a process that ends meanwhile leaves nothing that nobody knows of.)
    std::vector<std::string> both = old;
    both.insert(both.end(), added.begin(), added.end());
    if (!list_is("-", both)) {
      Log("cannot write the list of Windows' root certificates");
      ReleaseMutex(one);
      CloseHandle(one);
      return;
    }
    size_t at = 0;
    for (const std::string& data : wanted) {
      const std::string& name = added[at++];
      if (Replace(folder + name, data.substr(8))) now.push_back(name); else good = false;
    }
    for (const std::string& name : old) {
      if (stay.count(name) || !there(name)) continue;
      // The last one of this name goes into the place of this one, as behind a gap nobody looks.
      const std::string first = name.substr(0, 9);
      int n = atoi(name.c_str() + 9);
      while (there(first + std::to_string(n + 1))) n++;
      const std::string last = first + std::to_string(n);
      std::string data;
      if (last != name) {
        if (!ReadAll(folder + last, &data) || !Replace(folder + name, data)) {
          good = false;
          continue;
        }
        std::replace(now.begin(), now.end(), last, name);
        if (stay.erase(last)) stay.insert(name);
      }
      RemovePath(-100, folder + last, false);
    }
    // (Otherwise the sum is not there, and the next app that is opened does it again.)
    if (!list_is(good ? sum : "-", now)) Log("cannot write the list of Windows' root certificates");
    if (g_verbose) Log("%zu root certificates of Windows, %zu new files", roots.size(), added.size());
  }
  ReleaseMutex(one);
  CloseHandle(one);
}
