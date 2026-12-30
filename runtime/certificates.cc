// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// The person's certificates in Windows, also those on a smart card, for sites that ask who somebody is.  Windows shows
// which ones there are, and the person gives one to an app, as KeyChain of Android has it.  From then on that app may have
// something signed with it.  The key stays where Windows has it, and Windows asks for the number of a card by itself.
//
// All this is outside of boxes: an app has no way to certificates that were not given to it.

#include "engine.h"

#include <wincrypt.h>
#include <ncrypt.h>
#include <objbase.h>

#include <algorithm>

namespace {

struct FreeContext { void operator()(const CERT_CONTEXT* c) const { CertFreeCertificateContext(c); } };
struct CloseStore { void operator()(void* s) const { CertCloseStore(s, 0); } };
using Context = std::unique_ptr<const CERT_CONTEXT, FreeContext>;
using Store = std::unique_ptr<void, CloseStore>;

std::string Blob(const CERT_NAME_BLOB& b) { return std::string(reinterpret_cast<const char*>(b.pbData), b.cbData); }
std::string PlaceOfGiven(const std::string& app) { return "/data/system/certificates/" + app; }

Store Own() { return Store(CertOpenStore(CERT_STORE_PROV_SYSTEM_W, 0, 0, CERT_SYSTEM_STORE_CURRENT_USER | CERT_STORE_OPEN_EXISTING_FLAG | CERT_STORE_READONLY_FLAG, L"MY")); }

// SHA-256 of all of it.
std::string Print(PCCERT_CONTEXT c) {
  std::string sum(32, 0);
  DWORD size = 32;
  if (!CryptHashCertificate2(BCRYPT_SHA256_ALGORITHM, 0, nullptr, c->pbCertEncoded, c->cbCertEncoded, reinterpret_cast<BYTE*>(sum.data()), &size)) return "";
  std::string hex;
  for (const unsigned char b : sum) {
    char two[3];
    snprintf(two, sizeof two, "%02x", b);
    hex += two;
  }
  return hex;
}

// The number that keystore2 would give: those of the keeper's own keys never have the highest bit.
uint64_t Number(const std::string& print) { return strtoull(print.substr(0, 16).c_str(), nullptr, 16) | 1ull << 63; }

bool IsEc(PCCERT_CONTEXT c) { return strcmp(c->pCertInfo->SubjectPublicKeyInfo.Algorithm.pszObjId, szOID_ECC_PUBLIC_KEY) == 0; }
bool IsRsa(PCCERT_CONTEXT c) { return strcmp(c->pCertInfo->SubjectPublicKeyInfo.Algorithm.pszObjId, szOID_RSA_RSA) == 0; }

bool SaysWho(PCCERT_CONTEXT c) {
  DWORD size = 0;
  if (!CertGetEnhancedKeyUsage(c, 0, nullptr, &size)) return GetLastError() == static_cast<DWORD>(CRYPT_E_NOT_FOUND);
  std::vector<char> room(size);
  auto* uses = reinterpret_cast<CERT_ENHKEY_USAGE*>(room.data());
  if (!CertGetEnhancedKeyUsage(c, 0, uses, &size)) return false;
  if (uses->cUsageIdentifier == 0) return GetLastError() == static_cast<DWORD>(CRYPT_E_NOT_FOUND);  // (for all, or for nothing)
  return std::any_of(uses->rgpszUsageIdentifier, uses->rgpszUsageIdentifier + uses->cUsageIdentifier,
                     [](const char* one) { return strcmp(one, szOID_PKIX_KP_CLIENT_AUTH) == 0 || strcmp(one, szOID_ANY_ENHANCED_KEY_USAGE) == 0; });
}

// The certificate, and those above it as far as Windows knows them.
std::vector<Context> Above(PCCERT_CONTEXT c) {
  std::vector<Context> out;
  CERT_CHAIN_PARA how = {};
  how.cbSize = sizeof how;
  PCCERT_CHAIN_CONTEXT chain = nullptr;
  if (!CertGetCertificateChain(nullptr, c, nullptr, nullptr, &how, CERT_CHAIN_CACHE_ONLY_URL_RETRIEVAL, nullptr, &chain)) return out;
  for (DWORD i = 0; chain->cChain > 0 && i < chain->rgpChain[0]->cElement; i++) {
    out.emplace_back(CertDuplicateCertificateContext(chain->rgpChain[0]->rgpElement[i]->pCertContext));
  }
  CertFreeCertificateChain(chain);
  return out;
}

struct Question {
  HCERTSTORE from;
  HWND owner;
  std::wstring title, words;
  Context chosen;
};

DWORD WINAPI Choose(void* arg) {
  auto* q = static_cast<Question*>(arg);
  const bool com = SUCCEEDED(CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED));
  using Show = PCCERT_CONTEXT(WINAPI*)(HCERTSTORE, HWND, LPCWSTR, LPCWSTR, DWORD, DWORD, void*);
  const auto show = reinterpret_cast<Show>(reinterpret_cast<void*>(GetProcAddress(LoadLibraryExW(L"cryptui.dll", nullptr, LOAD_LIBRARY_SEARCH_SYSTEM32), "CryptUIDlgSelectCertificateFromStore")));
  if (show) q->chosen.reset(show(q->from, q->owner, q->title.c_str(), q->words.c_str(), 0, 0, nullptr));
  else Log("Windows has no window to choose a certificate");
  if (com) CoUninitialize();
  return 0;
}

Context Given(const std::string& app, uint64_t id) {
  const std::string all = "\n" + TextOf(PlaceOfGiven(app));
  const Store own = Own();
  for (PCCERT_CONTEXT c = nullptr; own && (c = CertEnumCertificatesInStore(own.get(), c)) != nullptr;) {
    const std::string print = Print(c);
    if (!print.empty() && Number(print) == id && all.find("\n" + print + "\n") != std::string::npos) return Context(c);
  }
  return nullptr;
}

std::vector<std::string> Lines(const std::string& text, char at) {
  std::vector<std::string> out;
  for (size_t start = 0; start < text.size();) {
    const size_t end = std::min(text.find(at, start), text.size());
    if (end > start) out.push_back(text.substr(start, end - start));
    start = end + 1;
  }
  return out;
}

std::string OfHex(const std::string& hex) {
  std::string out;
  for (size_t i = 0; i + 1 < hex.size(); i += 2) out += static_cast<char>(strtoul(hex.substr(i, 2).c_str(), nullptr, 16));
  return out;
}

}  // namespace

// `kinds`: "RSA;EC", or nothing for all; `by`: the names of whom the site trusts, or nothing.  The answer is the number of
// the one that the person gave, or nothing.
int64_t CertificateAsk(const std::string& app, HWND owner, const std::wstring& title, const std::wstring& words, const std::string& kinds,
                       const std::string& by, std::string* answer) {
  answer->clear();
  if (app.empty() || app.find_first_of("/\\:") != std::string::npos || app[0] == '.') return -kEPERM;
  const std::vector<std::string> kind = Lines(kinds, ';');
  std::vector<std::string> names;
  for (const std::string& one : Lines(by, ';')) names.push_back(OfHex(one));
  const Store own = Own(), some(CertOpenStore(CERT_STORE_PROV_MEMORY, 0, 0, 0, nullptr));
  if (!own || !some) return 0;  // (whoever never had a certificate has no store for them)
  int count = 0;
  for (PCCERT_CONTEXT c = nullptr; (c = CertEnumCertificatesInStore(own.get(), c)) != nullptr;) {
    DWORD size = 0;
    if (!CertGetCertificateContextProperty(c, CERT_KEY_PROV_INFO_PROP_ID, nullptr, &size) || CertVerifyTimeValidity(nullptr, c->pCertInfo) != 0 || !SaysWho(c)) continue;
    const char* is = IsRsa(c) ? "RSA" : IsEc(c) ? "EC" : nullptr;
    if (!is || (!kind.empty() && std::find(kind.begin(), kind.end(), is) == kind.end())) continue;
    if (!names.empty()) {
      const std::vector<Context> above = Above(c);
      const auto known = [&](PCCERT_CONTEXT one) { return std::find(names.begin(), names.end(), Blob(one->pCertInfo->Issuer)) != names.end(); };
      if (!known(c) && std::none_of(above.begin(), above.end(), [&](const Context& one) { return known(one.get()); })) continue;
    }
    if (CertAddCertificateContextToStore(some.get(), c, CERT_STORE_ADD_ALWAYS, nullptr)) count++;
  }
  if (count == 0) return 0;
  if (!owner) {  // (the app was closed meanwhile, or runs without a window)
    Log("there is no window to ask for a certificate: none is given");
    return 0;
  }
  Question q = {some.get(), owner, title, words, nullptr};
  HANDLE thread = CreateThread(nullptr, 1 << 20, Choose, &q, 0, nullptr);
  if (!thread) return -kENOMEM;
  WaitForSingleObject(thread, INFINITE);
  CloseHandle(thread);
  if (!q.chosen) return 0;
  const std::string print = Print(q.chosen.get()), before = TextOf(PlaceOfGiven(app));
  if (print.empty()) return -kEIO;
  if (("\n" + before).find("\n" + print + "\n") == std::string::npos) {
    CreateDirectoryW(PlaceOf("/data/system/certificates").c_str(), nullptr);
    if (!Replace(PlaceOfGiven(app), before + print + "\n")) return -kEIO;
  }
  char number[17];
  snprintf(number, sizeof number, "%016llx", static_cast<unsigned long long>(Number(print)));
  *answer = number;
  return 0;
}

bool CertificateGiven(const std::string& app, uint64_t id, std::string* one, std::string* above) {
  const Context c = Given(app, id);
  if (!c) return false;
  one->assign(reinterpret_cast<const char*>(c->pbCertEncoded), c->cbCertEncoded);
  above->clear();
  const std::vector<Context> all = Above(c.get());
  for (size_t i = 1; i < all.size(); i++) above->append(reinterpret_cast<const char*>(all[i]->pbCertEncoded), all[i]->cbCertEncoded);
  return true;
}

// The key of a certificate, which stays in Windows.
class KeyOf {
 public:
  explicit KeyOf(PCCERT_CONTEXT c) {
    DWORD kind = 0;
    if (CryptAcquireCertificatePrivateKey(c, CRYPT_ACQUIRE_ONLY_NCRYPT_KEY_FLAG, nullptr, &key_, &kind, &ours_)) return;
    Log("Windows does not give the key of a certificate: error %lx", GetLastError());
    key_ = 0;
  }
  ~KeyOf() {
    if (key_ && ours_) NCryptFreeObject(key_);
  }
  KeyOf(const KeyOf&) = delete;
  NCRYPT_KEY_HANDLE get() const { return key_; }

 private:
  HCRYPTPROV_OR_NCRYPT_KEY_HANDLE key_ = 0;
  BOOL ours_ = FALSE;
};

// Without a digest `what` is signed as it is.  Of an EC key come the two numbers, one after the other.
bool CertificateSigns(const std::string& app, uint64_t id, const wchar_t* digest, bool pss, const std::string& what, std::string* out) {
  const Context c = Given(app, id);
  if (!c) return false;
  const KeyOf key(c.get());
  if (!key.get()) return false;
  BCRYPT_PKCS1_PADDING_INFO old = {digest};
  BCRYPT_PSS_PADDING_INFO now = {digest, static_cast<ULONG>(what.size())};
  void* padding = IsEc(c.get()) ? nullptr : pss ? static_cast<void*>(&now) : &old;
  const DWORD flags = IsEc(c.get()) ? 0 : pss ? BCRYPT_PAD_PSS : BCRYPT_PAD_PKCS1;
  auto* data = reinterpret_cast<BYTE*>(const_cast<char*>(what.data()));
  DWORD size = 0;
  SECURITY_STATUS said = NCryptSignHash(key.get(), padding, data, static_cast<DWORD>(what.size()), nullptr, 0, &size, flags);
  if (said == 0) {
    out->resize(size);
    said = NCryptSignHash(key.get(), padding, data, static_cast<DWORD>(what.size()), reinterpret_cast<BYTE*>(out->data()), size, &size, flags);
    out->resize(size);
  }
  if (said != 0) Log("Windows does not sign with a certificate: error %lx", said);
  return said == 0;
}

// The private step of an RSA key alone, on a block that is as long as the key and has its padding already.
bool CertificateRaw(const std::string& app, uint64_t id, const std::string& block, std::string* out) {
  // A block 00 01 ff … ff 00 is what Windows makes when it signs in the older way.  Every card can do that, and not every
  // card can do the step alone.
  if (block.size() > 11 && block[0] == 0 && block[1] == 1) {
    const size_t end = block.find_first_not_of('\xff', 2);
    if (end != std::string::npos && end >= 10 && block[end] == 0) return CertificateSigns(app, id, nullptr, false, block.substr(end + 1), out);
  }
  const Context c = Given(app, id);
  if (!c) return false;
  const KeyOf key(c.get());
  if (!key.get()) return false;
  auto* data = reinterpret_cast<BYTE*>(const_cast<char*>(block.data()));
  DWORD size = static_cast<DWORD>(block.size());
  out->resize(size);
  const SECURITY_STATUS said = NCryptDecrypt(key.get(), data, size, nullptr, reinterpret_cast<BYTE*>(out->data()), size, &size, NCRYPT_NO_PADDING_FLAG);
  out->resize(said == 0 ? size : 0);
  if (said != 0) Log("Windows does not take the step of a key alone: error %lx", said);
  return said == 0;
}
