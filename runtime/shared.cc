// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// The shared storage (/storage/emulated/0), as a phone keeps it: every app sees its folders and
// puts files there, and what others have put there it reads and changes only as the person allowed.
//
// Windows itself refuses the rest: a box may only look at the folders (ShareStorage).  A new file is
// made here, outside of the box, and its access list gets one entry for the app that made it.  That
// entry is also how it is known whose file it is.  What Windows refused comes here as a question, and
// each time the answer of the person is read again: so what is taken away is gone for the next file.
// As in box.cc, whoever asks may be bad code.

#include "engine.h"

#include <accctrl.h>

#include <algorithm>
#include <set>

namespace {

std::string g_app;
PSID g_who;
SRWLOCK g_lock = SRWLOCK_INIT;
std::set<std::wstring> g_agreed;  // files that the person let the app change, until it ends
std::set<std::wstring> g_folders;  // folders that the person gave it, below the storage
bool g_loaded;

constexpr DWORD kReads = FILE_LIST_DIRECTORY | FILE_TRAVERSE | FILE_READ_EA | FILE_READ_ATTRIBUTES | READ_CONTROL | SYNCHRONIZE;
constexpr DWORD kKnows = FILE_READ_ATTRIBUTES | READ_CONTROL | SYNCHRONIZE;  // when a file was changed, and how long it is
constexpr size_t kMost = 20000;  // files in a folder that is moved

std::wstring Wide(const std::string& s) {
  std::wstring w(MultiByteToWideChar(CP_UTF8, 0, s.data(), static_cast<int>(s.size()), nullptr, 0), 0);
  MultiByteToWideChar(CP_UTF8, 0, s.data(), static_cast<int>(s.size()), w.data(), static_cast<int>(w.size()));
  return w;
}
std::string Utf8(const std::wstring& w) {
  std::string s(WideCharToMultiByte(CP_UTF8, 0, w.data(), static_cast<int>(w.size()), nullptr, 0, nullptr, nullptr), 0);
  WideCharToMultiByte(CP_UTF8, 0, w.data(), static_cast<int>(w.size()), s.data(), static_cast<int>(s.size()), nullptr, nullptr);
  return s;
}

// Whether one is the other or lies in it.
bool Within(const std::wstring& what, const std::wstring& folder) {
  return what.size() >= folder.size() && _wcsnicmp(what.c_str(), folder.c_str(), folder.size()) == 0 &&
         (what.size() == folder.size() || what[folder.size()] == L'\\');
}

struct Spot {
  std::wstring real;    // as Windows writes it, after all links
  std::wstring stream;  // ":name", or nothing
  std::wstring below;   // from the storage on; empty: the storage itself
  bool there = false, folder = false;
  bool own = false;     // in the folder that only this app has
};

// False: it is not in the shared storage, or it is what another app keeps there for itself.
bool Find(const std::wstring& place, Spot* out) {
  SetLastError(ERROR_ACCESS_DENIED);
  if (place.find(L"\\..") != std::wstring::npos || place.find(L'/') != std::wstring::npos) return false;
  const size_t colon = place.find(L':', 7);  // (the first one is that of the disk)
  const std::wstring base = place.substr(0, colon);
  if (colon != std::wstring::npos) out->stream = place.substr(colon);
  const DWORD what = GetFileAttributesW(base.c_str());
  out->there = what != INVALID_FILE_ATTRIBUTES;
  out->folder = out->there && (what & FILE_ATTRIBUTE_DIRECTORY);
  const size_t cut = base.find_last_of(L'\\');
  const std::wstring name = base.substr(cut + 1);
  std::wstring storage;
  if (!RealPlace(PlaceOf("/storage/emulated/0"), &storage) || !RealPlace(out->there ? base : base.substr(0, cut), &out->real)) return false;
  SetLastError(ERROR_ACCESS_DENIED);
  if (!out->there) {
    if (name.empty() || name.back() == L'.' || name.back() == L' ') return false;
    out->real += L"\\" + name;
  }
  if (!Within(out->real, storage)) return false;
  out->below = out->real.size() == storage.size() ? L"" : out->real.substr(storage.size() + 1);
  const std::wstring app(g_app.begin(), g_app.end());
  for (const wchar_t* one : {L"Android\\data", L"Android\\obb"}) {
    if (!Within(out->below, one)) continue;
    if (!Within(out->below, std::wstring(one) + L"\\" + app)) return false;
    out->own = true;
  }
  return true;
}

// An app made for Android 9 and before, or for 10 with a word in its manifest (Installer.java writes it down).
bool Old() {
  FileRef file;
  char now[64];
  const std::string home = "/data/app/" + g_app + "/";
  if (OpenPath(-100, home + "current", 0, 0, &file) != 0) return false;
  const int64_t n = file->Read(now, sizeof now, 0);
  if (n <= 0 || n == static_cast<int64_t>(sizeof now)) return false;
  return GetFileAttributesW(PlaceOf(home + std::string(now, n) + "/old-storage").c_str()) != INVALID_FILE_ATTRIBUTES;
}

bool All() {
  // (The app for files is a part of the engine, and no other app can have its name.)
  return g_app == "engine.files" || MayUse("allfiles") || (MayUse("files") && Old());
}

bool Media(const std::wstring& name) {
  static const wchar_t* const kEnds[] = {L"jpg", L"jpeg", L"png", L"gif", L"webp", L"bmp", L"heic", L"heif", L"avif", L"dng", L"svg",
      L"mp4", L"m4v", L"mkv", L"webm", L"mov", L"avi", L"3gp", L"3g2", L"ts", L"mpg", L"mpeg",
      L"mp3", L"m4a", L"aac", L"ogg", L"oga", L"opus", L"flac", L"wav", L"amr", L"mid", L"midi", L"wma"};
  const size_t dot = name.rfind(L'.');
  if (dot == std::wstring::npos) return false;
  return std::any_of(std::begin(kEnds), std::end(kEnds), [&](const wchar_t* end) { return _wcsicmp(end, name.c_str() + dot + 1) == 0; });
}

std::string FoldersFile() { return "/data/system/folders/" + g_app; }

bool InFolder(const std::wstring& below) {
  Lock lock(&g_lock);
  if (!g_loaded) {
    g_loaded = true;
    FileRef file;
    std::string text(1 << 16, 0);
    if (OpenPath(-100, FoldersFile(), 0, 0, &file) == 0) {
      const int64_t n = file->Read(text.data(), text.size(), 0);
      text.resize(n > 0 ? n : 0);
      for (size_t at = 0; at < text.size();) {
        const size_t end = std::min(text.find('\n', at), text.size());
        if (end > at) g_folders.insert(Wide(text.substr(at, end - at)));
        at = end + 1;
      }
    }
  }
  return std::any_of(g_folders.begin(), g_folders.end(), [&](const std::wstring& one) { return Within(below, one); });
}

bool Agreed(const std::wstring& real) {
  Lock lock(&g_lock);
  return g_agreed.count(real) != 0;
}

// (A new file belongs to whoever makes it.)
bool MayChange(const Spot& s) {
  if (!s.there || s.own) return true;
  return (!s.folder && (HasAccess(s.real, g_who) || Agreed(s.real))) || InFolder(s.below) || All();
}

bool MayRead(const Spot& s) { return MayChange(s) || (Media(s.real) && MayUse("files")); }

// A folder belongs to nobody; what is in it does.
bool MayMove(const std::wstring& folder, size_t* left) {
  std::vector<HostEntry> all;
  if (!ListHost(folder, &all)) return false;
  for (const HostEntry& e : all) {
    if (e.name == L"." || e.name == L"..") continue;
    const std::wstring one = folder + L"\\" + e.name;
    if ((*left)-- == 0) return false;
    if (e.attributes & FILE_ATTRIBUTE_REPARSE_POINT) return false;
    if (e.attributes & FILE_ATTRIBUTE_DIRECTORY ? !MayMove(one, left) : !HasAccess(one, g_who) && !Agreed(one)) return false;
  }
  return true;
}

int64_t Refuse(DWORD error = ERROR_ACCESS_DENIED) {
  SetLastError(error);
  return 0;
}

int64_t OpenShared(const Spot& s, DWORD access, DWORD share, DWORD how, DWORD flags, HANDLE* handle) {
  const bool writes = (access & ~(GENERIC_READ | FILE_READ_ATTRIBUTES)) || how == CREATE_ALWAYS || how == TRUNCATE_EXISTING;
  if (!s.there) {
    if (how == OPEN_EXISTING || how == TRUNCATE_EXISTING) return Refuse(ERROR_FILE_NOT_FOUND);
    if (!s.stream.empty()) return Refuse();
    // (Only if it is new, so that nobody gets a file that another app makes at this moment.)
    HANDLE h = CreateFileW(s.real.c_str(), access, share, nullptr, CREATE_NEW, flags, nullptr);
    if (h == INVALID_HANDLE_VALUE) return Refuse(GetLastError() == ERROR_FILE_EXISTS && how != CREATE_NEW ? ERROR_ACCESS_DENIED : GetLastError());
    if (!GiveAccess(s.real, g_who, kChange, NO_INHERITANCE)) {
      CloseHandle(h);
      DeleteFileW(s.real.c_str());
      return Refuse();
    }
    *handle = h;
    return 1;
  }
  if (s.folder ? writes && !s.own && !All() : writes ? !MayChange(s) : (access & GENERIC_READ) && !MayRead(s)) return Refuse();
  HANDLE h = CreateFileW((s.real + s.stream).c_str(), access, share, nullptr, how, flags, nullptr);
  if (h == INVALID_HANDLE_VALUE) return 0;
  *handle = h;
  return 1;
}

int64_t MoveShared(const Spot& from, const Spot& to) {
  if (!from.there) return Refuse(ERROR_FILE_NOT_FOUND);
  if (!from.stream.empty() || !to.stream.empty() || from.below.empty() || to.below.empty()) return Refuse();
  if (to.there && (to.folder || !MayChange(to))) return Refuse();
  if (from.folder) {
    // (The rights of what is in it would stay those of the folder where it was: the program copies then.)
    if (from.own != to.own) return Refuse(ERROR_NOT_SAME_DEVICE);
    size_t left = kMost;
    // The folders that every phone has stay where they are.
    if (from.below.find(L'\\') == std::wstring::npos && !All()) return Refuse();
    if (!InFolder(from.below) && !All() && !MayMove(from.real, &left)) return Refuse();
  } else if (!MayChange(from)) {
    return Refuse();
  }
  const bool mine = !from.folder && (from.own || HasAccess(from.real, g_who)), agreed = Agreed(from.real);
  if (!MoveAs(from.real, to.real, 0)) return 0;
  if (mine && !GiveAccess(to.real, g_who, kChange, NO_INHERITANCE)) Log("%ls belongs to nobody now", to.real.c_str());
  if (agreed) {
    Lock lock(&g_lock);
    g_agreed.erase(from.real);
    g_agreed.insert(to.real);
  }
  return 1;
}

}  // namespace

void ServeShared(const std::string& app, PSID who) {
  g_app = app;
  g_who = who;
}

// Every box sees the folders, how long a file is and when it was changed, and nothing more.
bool ShareStorage(const std::wstring& place, PSID all) {
  std::vector<uint8_t> user(256), system(SECURITY_MAX_SID_SIZE), administrators(SECURITY_MAX_SID_SIZE);
  HANDLE token = nullptr;
  DWORD n = static_cast<DWORD>(user.size()), a = SECURITY_MAX_SID_SIZE, b = a, e = 0;
  if (!OpenProcessToken(GetCurrentProcess(), TOKEN_QUERY, &token) || !GetTokenInformation(token, TokenUser, user.data(), n, &n) ||
      !CreateWellKnownSid(WinLocalSystemSid, nullptr, system.data(), &a) ||
      !CreateWellKnownSid(WinBuiltinAdministratorsSid, nullptr, administrators.data(), &b)) {
    e = GetLastError();
  }
  if (token) CloseHandle(token);
  std::vector<uint64_t> room(256);
  PACL list = reinterpret_cast<PACL>(room.data());
  if (e == 0 && !InitializeAcl(list, static_cast<DWORD>(room.size() * 8), ACL_REVISION)) e = GetLastError();
  const auto add = [&](PSID who, DWORD rights, DWORD below) {
    if (e == 0 && !AddAccessAllowedAceEx(list, ACL_REVISION, below, rights, who)) e = GetLastError();
  };
  constexpr DWORD kBoth = CONTAINER_INHERIT_ACE | OBJECT_INHERIT_ACE;
  add(reinterpret_cast<TOKEN_USER*>(user.data())->User.Sid, FILE_ALL_ACCESS, kBoth);
  add(system.data(), FILE_ALL_ACCESS, kBoth);
  add(administrators.data(), FILE_ALL_ACCESS, kBoth);
  add(all, kReads, CONTAINER_INHERIT_ACE);
  add(all, kKnows, OBJECT_INHERIT_ACE | INHERIT_ONLY_ACE);
  if (e == 0) e = SetAccess(place, list, true);
  if (e) Log("no box: the access list of the shared storage: error %lu", e);
  return e == 0;
}

int64_t SharedFile(const std::vector<std::string>& words, const std::wstring& place, const std::wstring& to, HANDLE* handle, std::string* answer) {
  const auto number = [&words](size_t i) { return i < words.size() ? static_cast<DWORD>(strtoul(words[i].c_str(), nullptr, 10)) : 0; };
  const std::string& what = words[1];
  Spot s;
  if (!Find(place, &s)) return 0;
  if (what == "open" && words.size() == 7) {
    constexpr DWORD kMay = GENERIC_READ | GENERIC_WRITE | FILE_READ_ATTRIBUTES | FILE_WRITE_ATTRIBUTES | DELETE;
    return OpenShared(s, number(3) & kMay, number(4), number(5), number(6) & (FILE_FLAG_BACKUP_SEMANTICS | 0xFFFF), handle);
  }
  if (what == "attributes") {
    const DWORD now = GetFileAttributesW(s.real.c_str());
    *answer = std::to_string(now);
    return now != INVALID_FILE_ATTRIBUTES;
  }
  if (what == "folder") return s.stream.empty() && !s.there ? CreateDirectoryW(s.real.c_str(), nullptr) : Refuse(ERROR_ALREADY_EXISTS);
  if (what == "move") {
    Spot t;
    return Find(to, &t) ? MoveShared(s, t) : 0;
  }
  if (!s.there) return Refuse(ERROR_FILE_NOT_FOUND);
  if (what == "set") return (s.folder ? s.own || All() : MayChange(s)) ? SetFileAttributesW(s.real.c_str(), number(3)) : Refuse();
  if (what == "delete") return !s.folder && MayChange(s) ? DeleteFileW((s.real + s.stream).c_str()) : Refuse();
  // (Windows takes only an empty one away.)
  if (what == "away") return s.folder && (s.below.find(L'\\') != std::wstring::npos || All()) ? RemoveDirectoryW(s.real.c_str()) : Refuse();
  return Refuse(ERROR_INVALID_PARAMETER);
}

// ---------------------------------------------------------------- what the person is asked for (shell.cc)
bool SharedPlaces(const std::vector<std::string>& paths, std::vector<std::wstring>* out) {
  std::set<std::wstring> all;
  for (const std::string& path : paths) {
    Spot s;
    if (!Find(PlaceOf(path), &s) || !s.there || s.folder || !s.stream.empty()) return false;
    all.insert(s.real);
  }
  out->assign(all.begin(), all.end());
  return !all.empty();
}

void ShareAgreed(const std::vector<std::wstring>& places) {
  Lock lock(&g_lock);
  g_agreed.insert(places.begin(), places.end());
}

// As on a phone nobody gives all of the storage, all downloads, or what belongs to other apps.
bool SharedFolder(const std::string& path, std::wstring* out) {
  Spot s;
  if (!Find(PlaceOf(path), &s) || !s.folder || !s.stream.empty() || s.below.empty()) return false;
  if (_wcsicmp(s.below.c_str(), L"Download") == 0 || Within(s.below, L"Android")) return false;
  *out = s.below;
  return true;
}

std::string ShareFolder(const std::wstring& below) {
  InFolder(L"");  // (those of before are read)
  Lock lock(&g_lock);
  g_folders.insert(below);
  std::string text;
  for (const std::wstring& one : g_folders) text += Utf8(one) + "\n";
  return text;
}
