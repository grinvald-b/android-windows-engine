// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// What this computer trusts, Android's apps trust.  The root certificates of
// Windows go next to those that came with Android, so an internet filter or a
// workplace that reads secure pages works for the apps as for any browser.

#include "engine.h"

#include <wincrypt.h>

#include <stdio.h>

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
bool WriteAll(const std::string& path, const std::string& data) {
  FileRef f;
  if (OpenPath(-100, path, 1 | 0100 | 01000, 0644, &f) != 0) return false;  // O_CREAT | O_TRUNC
  return f->Write(data.data(), data.size(), -1) == static_cast<int64_t>(data.size());
}

}  // namespace

void AddWindowsRoots() {
  const std::string folder = "/apex/com.android.conscrypt/cacerts/", list = folder + "../windows-roots";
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
    for (size_t at = before.find('\n'); at != std::string::npos && at + 1 < before.size();) {
      const size_t end = before.find('\n', at + 1);
      if (end == std::string::npos) break;
      RemovePath(-100, folder + before.substr(at + 1, end - at - 1), false);
      at = end;
    }
    std::string names = sum + "\n";
    Stat s;
    for (const Root& r : roots) {
      int n = 0;  // Android reads name.0, name.1 and so on, until one is missing
      while (StatPath(-100, folder + r.name + "." + std::to_string(n), true, &s) == 0) n++;
      const std::string name = r.name + "." + std::to_string(n);
      if (WriteAll(folder + name, r.data)) names += name + "\n";
    }
    if (!WriteAll(list, names)) Log("cannot write the list of Windows' root certificates");
    if (g_verbose) Log("%zu root certificates of Windows", roots.size());
  }
  ReleaseMutex(one);
  CloseHandle(one);
}
