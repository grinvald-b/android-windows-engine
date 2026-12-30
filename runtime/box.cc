// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// Each app in a box of its own (an AppContainer of Windows), so that its native code too
// reaches only what is the app's: not the person's files, not what other apps keep, and
// not other programs.
//
// The first process of an app starts itself once more inside the box and stays outside of
// it, to do there for the app what Windows lets no box do: show the dialog that chooses a
// file, open another app or a page, the picture next to the clock, the camera, the microphone, the
// question what the app may do, and files of the person in the folders of mounts.txt and those
// that were chosen.  Everybody inside the box may ask, also native code of the app, so each
// question is checked here as if a stranger asked.
//
// What a box may touch says the access list of each folder:
//   the Android folder, the program    to read, for all boxes: also the code of other apps, what the
//                                      person allows, and the settings
//   kShared                            to change, for all boxes; so apps share what they do on a phone
//   the shared storage                 its folders to look at, for all boxes; a file to change, for the box
//                                      of the app that made it; the rest shared.cc decides, outside
//   kPrivate, a folder for each app    to change, for the box of that app only, and nobody else sees it
//   kKept                              nobody: keeper.cc, outside, has the keys of all apps
//   /data/app-lib, and where the machine code of an app is kept (oat beside its APK)
//                                      to change, for the box of that app only

#include "engine.h"

#include <winsock2.h>
#include <aclapi.h>
#include <sddl.h>
#include <userenv.h>

#include <algorithm>

namespace {

// Folders with a folder for each app in it.
const char* const kPrivate[] = {"/data/user/0", "/data/user_de/0", "/data/system/boxes",
                                "/storage/emulated/0/Android/data", "/storage/emulated/0/Android/obb"};
const char* const kShared[] = {"/data/sent", "/data/system/media"};
constexpr char kStorage[] = "/storage/emulated/0";  // shared.cc
constexpr wchar_t kPipeVariable[] = L"ENGINE_BOX";
constexpr char kKept[] = "/data/system/keys";
constexpr char kForm[] = "5";  // of the access lists; another number and they are made anew

std::wstring g_pipe;  // where the box asks; empty outside of one
HANDLE g_job;

uint64_t Hash(const std::wstring& s) {
  uint64_t hash = 14695981039346656037ull;
  for (wchar_t c : s) hash = (hash ^ towlower(c)) * 1099511628211ull;
  return hash;
}

std::wstring Number(uint64_t n) {
  wchar_t text[20];
  swprintf(text, 20, L"%016llx", static_cast<unsigned long long>(n));
  return text;
}

template <typename T>
T From(const wchar_t* library, const char* name) {
  return reinterpret_cast<T>(reinterpret_cast<void*>(GetProcAddress(LoadLibraryW(library), name)));
}

// ---------------------------------------------------------------- who
struct Identities {
  PSID app = nullptr;                 // this app only
  PSID all = nullptr;                 // every app of this Android folder
  std::vector<SID_AND_ATTRIBUTES> capabilities;
};

PSID Capability(const std::wstring& name) {
  using Derive = BOOL(WINAPI*)(LPCWSTR, PSID**, DWORD*, PSID**, DWORD*);
  static const auto derive = From<Derive>(L"kernelbase.dll", "DeriveCapabilitySidsFromName");
  PSID *groups = nullptr, *sids = nullptr;
  DWORD group_count = 0, count = 0;
  if (!derive || !derive(name.c_str(), &groups, &group_count, &sids, &count) || count == 0) return nullptr;
  return sids[0];  // (they live as long as the process)
}

// The name for Windows: this Android folder, and the app in it.
std::wstring Phone() { return L"androidEngine." + Number(Hash(HostRoot())); }
std::wstring BoxName(const std::string& app) { return Phone() + L"." + Number(Hash(std::wstring(app.begin(), app.end()))); }

bool Identify(const std::string& app, Identities* out) {
  using Create = HRESULT(WINAPI*)(PCWSTR, PCWSTR, PCWSTR, PSID_AND_ATTRIBUTES, DWORD, PSID*);
  using Derive = HRESULT(WINAPI*)(PCWSTR, PSID*);
  const auto create = From<Create>(L"userenv.dll", "CreateAppContainerProfile");
  const auto derive = From<Derive>(L"userenv.dll", "DeriveAppContainerSidFromAppContainerName");
  if (!create || !derive) return false;
  // Windows starts nothing in a box that it does not know (CreateProcess: error 2).  It keeps
  // the box until the app is removed.
  const std::wstring box = BoxName(app), name(app.begin(), app.end());
  HRESULT e = create(box.c_str(), name.c_str(), L"An Android app", nullptr, 0, &out->app);
  if (e == HRESULT_FROM_WIN32(ERROR_ALREADY_EXISTS)) e = derive(box.c_str(), &out->app);
  if (FAILED(e)) {
    Log("Windows makes no box for %s: %lx", app.c_str(), static_cast<unsigned long>(e));
    return false;
  }
  if (!(out->all = Capability(Phone()))) return false;
  out->capabilities.push_back({out->all, SE_GROUP_ENABLED});
  // (No microphone and no camera: those the process outside lends, once the person allowed it.)
  for (const wchar_t* one : {L"internetClient", L"internetClientServer", L"privateNetworkClientServer"}) {
    if (PSID sid = Capability(one)) out->capabilities.push_back({sid, SE_GROUP_ENABLED});
  }
  return true;
}

// ---------------------------------------------------------------- what they may touch
constexpr DWORD kLook = FILE_GENERIC_READ | FILE_GENERIC_EXECUTE;
constexpr DWORD kBelow = SUB_CONTAINERS_AND_OBJECTS_INHERIT;
}  // namespace

DWORD SetAccess(const std::wstring& place, PACL list, bool alone) {
  std::wstring path = place;
  return SetNamedSecurityInfoW(path.data(), SE_FILE_OBJECT,
                               DACL_SECURITY_INFORMATION | (alone ? PROTECTED_DACL_SECURITY_INFORMATION : 0u), nullptr, nullptr, list, nullptr);
}

// Adds one right to the list of a file or folder; alone: nothing comes from the folders above
// any more but what the person, Windows and the administrators have.
bool GiveAccess(const std::wstring& place, PSID who, DWORD what, DWORD below, bool alone) {
  PACL old = nullptr, now = nullptr;
  PSECURITY_DESCRIPTOR all = nullptr;
  std::wstring path = place;
  DWORD e = GetNamedSecurityInfoW(path.data(), SE_FILE_OBJECT, DACL_SECURITY_INFORMATION, nullptr, nullptr, &old, nullptr, &all);
  if (e == 0) {
    std::vector<EXPLICIT_ACCESSW> entries;
    const auto add = [&entries](PSID sid, DWORD rights, DWORD inherit) {
      EXPLICIT_ACCESSW a = {};
      a.grfAccessPermissions = rights;
      a.grfAccessMode = SET_ACCESS;
      a.grfInheritance = inherit;
      a.Trustee.TrusteeForm = TRUSTEE_IS_SID;
      a.Trustee.TrusteeType = TRUSTEE_IS_UNKNOWN;
      a.Trustee.ptstrName = static_cast<LPWSTR>(sid);
      entries.push_back(a);
    };
    std::vector<uint8_t> user(256), system(SECURITY_MAX_SID_SIZE), administrators(SECURITY_MAX_SID_SIZE);
    if (alone) {
      HANDLE token = nullptr;
      DWORD n = static_cast<DWORD>(user.size()), a = SECURITY_MAX_SID_SIZE, b = a;
      if (!OpenProcessToken(GetCurrentProcess(), TOKEN_QUERY, &token) ||
          !GetTokenInformation(token, TokenUser, user.data(), n, &n) ||
          !CreateWellKnownSid(WinLocalSystemSid, nullptr, system.data(), &a) ||
          !CreateWellKnownSid(WinBuiltinAdministratorsSid, nullptr, administrators.data(), &b)) {
        e = GetLastError();
      }
      if (token) CloseHandle(token);
      add(reinterpret_cast<TOKEN_USER*>(user.data())->User.Sid, FILE_ALL_ACCESS, kBelow);
      add(system.data(), FILE_ALL_ACCESS, kBelow);
      add(administrators.data(), FILE_ALL_ACCESS, kBelow);
      old = nullptr;
    }
    add(who, what, below);
    if (e == 0) e = SetEntriesInAclW(static_cast<ULONG>(entries.size()), entries.data(), old, &now);
    if (e == 0) e = SetAccess(place, now, alone);
  }
  if (now) LocalFree(now);
  if (all) LocalFree(all);
  if (e) Log("no box: the access list of %ls: error %lu", place.c_str(), e);
  return e == 0;
}

// Whether the list has a right for this one already, that did not come from the folders above.
// (To write it goes through every file below.)
bool HasAccess(const std::wstring& place, PSID who) {
  PACL list = nullptr;
  PSECURITY_DESCRIPTOR all = nullptr;
  if (GetNamedSecurityInfoW(place.c_str(), SE_FILE_OBJECT, DACL_SECURITY_INFORMATION, nullptr, nullptr, &list, nullptr, &all)) return false;
  bool found = false;
  void* entry;
  for (DWORD i = 0; list && !found && GetAce(list, i, &entry); i++) {
    const auto* a = static_cast<const ACCESS_ALLOWED_ACE*>(entry);
    found = a->Header.AceType == ACCESS_ALLOWED_ACE_TYPE && !(a->Header.AceFlags & INHERITED_ACE) &&
            EqualSid(const_cast<DWORD*>(&a->SidStart), who);
  }
  LocalFree(all);
  return found;
}

namespace {

bool MakeFolder(const std::wstring& place) {
  return CreateDirectoryW(place.c_str(), nullptr) || GetLastError() == ERROR_ALREADY_EXISTS;
}

// With all folders above it, in the Android folder.  Empty: it is a link to another place there.
std::wstring FolderOf(const std::string& path) {
  Stat s;
  const std::wstring place = PlaceOf(path);
  if (StatPath(-100, path, false, &s) == 0 && (s.mode & 0170000) == 0120000) return L"";
  for (size_t at = HostRoot().size() + 1; at < place.size(); at++) {
    if (place[at] == L'\\') MakeFolder(place.substr(0, at));
  }
  if (!MakeFolder(place)) Log("no box: the folder %ls: error %lu", place.c_str(), GetLastError());
  return place;
}

// Android's number for each app comes from this one (Store.java), which boxes only read.
void MakeNumber() {
  const std::wstring place = HostRoot() + L"\\data\\system\\number";
  uint8_t random[32];
  FileRef source;
  if (OpenPath(-100, "/dev/urandom", 0, 0, &source) != 0 || source->Read(random, sizeof random, 0) != sizeof random) return;
  HANDLE h = CreateFileW(place.c_str(), GENERIC_WRITE, 0, nullptr, CREATE_NEW, 0, nullptr);
  if (h == INVALID_HANDLE_VALUE) return;  // (there is one)
  DWORD n;
  WriteFile(h, random, sizeof random, &n, nullptr);
  CloseHandle(h);
}

std::wstring ProgramFolder() {
  wchar_t own[32768];
  const std::wstring program(own, GetModuleFileNameW(nullptr, own, 32768));
  return program.substr(0, program.find_last_of(L'\\'));
}

// Once for an Android folder.  Files that are made later take the rights of their folder.
bool OpenFolders(const Identities& who) {
  const std::wstring root = HostRoot(), note = root + L"\\data\\system\\boxes\\.made";
  const std::string wanted = kForm + std::string(" ") + std::to_string(Hash(root + ProgramFolder()));
  HANDLE h = CreateFileW(note.c_str(), GENERIC_READ, FILE_SHARE_READ, nullptr, OPEN_EXISTING, 0, nullptr);
  if (h != INVALID_HANDLE_VALUE) {
    char text[64] = {};
    DWORD n = 0;
    const bool same = ReadFile(h, text, sizeof text - 1, &n, nullptr) && wanted == text;
    CloseHandle(h);
    if (same) return true;
  }
  const uint64_t began = Nanoseconds(1);
  MakeFolder(root + L"\\data\\system");
  MakeNumber();
  // (All boxes could change "data" once, so it needs its own list and not only that of the root.)
  if (!GiveAccess(ProgramFolder(), who.all, kLook, kBelow) || !GiveAccess(root, who.all, kLook, kBelow) ||
      !GiveAccess(root + L"\\data", who.all, kLook, kBelow)) {
    return false;
  }
  for (const char* one : kShared) {
    const std::wstring place = FolderOf(one);
    if (!place.empty() && !GiveAccess(place, who.all, kChange, kBelow)) return false;
  }
  // (Google's services were in the process of each app once, and what they kept was open to all of them.)
  std::vector<std::wstring> closed = {PlaceOf("/data/system/accounts"), FolderOf(kKept)};
  // (And each app could change the files of its own keys.)
  WIN32_FIND_DATAW data;
  if (const HANDLE find = FindFirstFileW((closed.back() + L"\\*").c_str(), &data); find != INVALID_HANDLE_VALUE) {
    const std::wstring keys = closed.back() + L"\\";
    do {
      if ((data.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY) && data.cFileName[0] != L'.') closed.push_back(keys + data.cFileName);
    } while (FindNextFileW(find, &data));
    FindClose(find);
  }
  for (const char* one : kPrivate) {
    for (const char* theirs : {"/com.google.android.gms", "/com.android.vending"}) closed.push_back(PlaceOf(one + std::string(theirs)));
  }
  for (const std::wstring& place : closed) {
    if (GetFileAttributesW(place.c_str()) != INVALID_FILE_ATTRIBUTES && !GiveAccess(place, who.all, 0, NO_INHERITANCE, true)) return false;
  }
  // (All boxes could change all of "/storage" before.)
  const std::wstring storage = FolderOf(kStorage);
  if (!GiveAccess(PlaceOf("/storage"), who.all, kLook, kBelow) || storage.empty() || !ShareStorage(storage, who.all)) return false;
  for (const char* one : {"/data/app", "/data/app-lib", "/data/system/permissions", "/data/system/folders"}) FolderOf(one);
  for (const char* one : kPrivate) {
    const std::wstring place = FolderOf(one);  // (or empty: a link to one of the others)
    if (!place.empty() && !GiveAccess(place, who.all, kLook, NO_INHERITANCE, true)) return false;
  }
  h = CreateFileW(note.c_str(), GENERIC_WRITE, 0, nullptr, CREATE_ALWAYS, 0, nullptr);
  if (h == INVALID_HANDLE_VALUE) return false;
  DWORD n;
  WriteFile(h, wanted.data(), static_cast<DWORD>(wanted.size()), &n, nullptr);
  CloseHandle(h);
  if (g_verbose) Log("the folders are ready for boxes, in %llu ms", (Nanoseconds(1) - began) / 1000000);
  return true;
}

bool OwnFolders(const Identities& who, const std::string& app) {
  for (const char* one : kPrivate) {
    Stat s;
    if (StatPath(-100, one, false, &s) == 0 && (s.mode & 0170000) == 0120000) continue;
    const std::wstring place = PlaceOf(one + ("/" + app));
    if (!MakeFolder(place) || (!HasAccess(place, who.app) && !GiveAccess(place, who.app, kChange, kBelow))) return false;
  }
  std::vector<std::string> code = {"/data/app-lib/" + app};
  FileRef file;
  char now[64];  // the version in use (Installed.java)
  if (OpenPath(-100, "/data/app/" + app + "/current", 0, 0, &file) == 0) {
    const int64_t n = file->Read(now, sizeof now, 0);
    if (n > 0 && n < static_cast<int64_t>(sizeof now)) code.push_back("/data/app/" + app + "/" + std::string(now, n) + "/oat");
  }
  for (const std::string& one : code) {
    const std::wstring place = PlaceOf(one);
    if (!MakeFolder(place) || (!HasAccess(place, who.app) && !GiveAccess(place, who.app, kChange, kBelow))) return false;
  }
  return true;
}

// ---------------------------------------------------------------- questions
// Each on a connection of its own:  how many words, and each with its length;
// back: the result, a handle for the one who asks, and an answer.
struct Reply {
  int64_t result;
  uint64_t handle;
  uint32_t error, size;
};

}  // namespace
bool ReadAll(HANDLE h, void* data, size_t size) {
  for (DWORD n; size != 0; size -= n, data = static_cast<char*>(data) + n) {
    if (!ReadFile(h, data, static_cast<DWORD>(size), &n, nullptr) || n == 0) return false;
  }
  return true;
}
bool WriteAll(HANDLE h, const void* data, size_t size) {
  for (DWORD n; size != 0; size -= n, data = static_cast<const char*>(data) + n) {
    if (!WriteFile(h, data, static_cast<DWORD>(size), &n, nullptr) || n == 0) return false;
  }
  return true;
}

namespace {
std::string Bytes(const std::wstring& w) { return std::string(reinterpret_cast<const char*>(w.data()), w.size() * 2); }
std::wstring Letters(const std::string& s) {
  std::wstring w(s.size() / 2, 0);
  memcpy(w.data(), s.data(), w.size() * 2);
  return w;
}

}  // namespace
// The place itself, after links in Windows, as the disk writes it.
bool RealPlace(const std::wstring& what, std::wstring* out) {
  HANDLE h = CreateFileW(what.c_str(), FILE_READ_ATTRIBUTES, 7, nullptr, OPEN_EXISTING, FILE_FLAG_BACKUP_SEMANTICS, nullptr);
  if (h == INVALID_HANDLE_VALUE) return false;
  wchar_t text[32768];
  const DWORD n = GetFinalPathNameByHandleW(h, text, 32768, 0);
  CloseHandle(h);
  if (n == 0 || n >= 32768) return false;
  out->assign(text, n);
  return true;
}
namespace {

// Whether this lies in a folder that was given to the app, also after links in Windows.
bool Given(const std::wstring& place, bool there) {
  const auto within = [](const std::wstring& what, const std::wstring& folder) {
    return what.size() >= folder.size() && _wcsnicmp(what.c_str(), folder.c_str(), folder.size()) == 0 &&
           (what.size() == folder.size() || folder.back() == L'\\' || what[folder.size()] == L'\\');
  };
  if (place.find(L"\\..") != std::wstring::npos || place.find(L'/') != std::wstring::npos) return false;
  // (Another stream of a file is as the file.)
  const std::wstring file = place.substr(0, place.find(L':', 7));
  const std::wstring look = there ? file : file.substr(0, file.find_last_of(L'\\'));
  std::wstring here, folder;
  for (const auto& [path, mount] : Mounts()) {
    if (!within(file, mount)) continue;
    // What was chosen to be saved may be gone; then only this one file may come again.
    if (!there && file.size() == mount.size()) return true;
    return RealPlace(look, &here) && RealPlace(mount, &folder) && within(here, folder);
  }
  return false;
}

}  // namespace
// As in Linux: whoever has the old file open keeps it.  (Not every disk can do that.)
bool MoveAs(const std::wstring& from, const std::wstring& to, DWORD more) {
  constexpr DWORD kReplace = 1, kPosix = 2, kAlsoReadOnly = 0x40;
  const HANDLE h = CreateFileW(from.c_str(), DELETE | SYNCHRONIZE, FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE, nullptr,
                               OPEN_EXISTING, FILE_FLAG_BACKUP_SEMANTICS | FILE_FLAG_OPEN_REPARSE_POINT |
                                                  (more & MOVEFILE_WRITE_THROUGH ? FILE_FLAG_WRITE_THROUGH : 0), nullptr);
  if (h != INVALID_HANDLE_VALUE) {
    const DWORD bytes = static_cast<DWORD>(to.size() * sizeof(wchar_t));
    std::vector<uint64_t> room((sizeof(FILE_RENAME_INFO) + bytes) / 8 + 1);
    FILE_RENAME_INFO* info = reinterpret_cast<FILE_RENAME_INFO*>(room.data());
    const DWORD flags = kReplace | kPosix | kAlsoReadOnly;
    memcpy(info, &flags, sizeof flags);  // (older headers call it ReplaceIfExists)
    info->FileNameLength = bytes;
    memcpy(info->FileName, to.data(), bytes);
    const bool done = SetFileInformationByHandle(h, static_cast<FILE_INFO_BY_HANDLE_CLASS>(22),  // FileRenameInfoEx
                                                 info, static_cast<DWORD>(room.size() * 8));
    CloseHandle(h);
    if (done) return true;
  }
  return MoveFileExW(from.c_str(), to.c_str(), MOVEFILE_REPLACE_EXISTING | more);
}
namespace {

int64_t Files(const std::vector<std::string>& words, HANDLE* handle, std::string* answer) {
  const auto number = [&words](size_t i) { return i < words.size() ? static_cast<DWORD>(strtoul(words[i].c_str(), nullptr, 10)) : 0; };
  if (words.size() < 3) return -kEINVAL;
  const std::string& what = words[1];
  const std::wstring place = Letters(words[2]);
  const bool there = GetFileAttributesW(place.c_str()) != INVALID_FILE_ATTRIBUTES;
  if (!Given(place, there)) return SharedFile(words, place, words.size() > 3 ? Letters(words[3]) : L"", handle, answer);
  if (what == "open" && words.size() == 7) {
    constexpr DWORD kMay = GENERIC_READ | GENERIC_WRITE | FILE_READ_ATTRIBUTES | FILE_WRITE_ATTRIBUTES | DELETE;
    const DWORD flags = number(6) & (FILE_FLAG_BACKUP_SEMANTICS | FILE_FLAG_OVERLAPPED | 0xFFFF);
    *handle = CreateFileW(place.c_str(), number(3) & kMay, number(4), nullptr, number(5), flags, nullptr);
    if (*handle == INVALID_HANDLE_VALUE) *handle = nullptr;
    return *handle != nullptr;
  }
  if (what == "attributes") {
    const DWORD now = GetFileAttributesW(place.c_str());
    *answer = std::to_string(now);
    return now != INVALID_FILE_ATTRIBUTES;
  }
  if (what == "set") return SetFileAttributesW(place.c_str(), number(3));
  if (what == "delete") return DeleteFileW(place.c_str());
  if (what == "folder") return CreateDirectoryW(place.c_str(), nullptr);
  if (what == "away") return RemoveDirectoryW(place.c_str());
  if (what == "move" && words.size() == 4) {
    const std::wstring to = Letters(words[3]);
    if (!Given(to, GetFileAttributesW(to.c_str()) != INVALID_FILE_ATTRIBUTES)) {
      SetLastError(ERROR_ACCESS_DENIED);  // (as between two disks, a program copies then)
      return 0;
    }
    return MoveAs(place, to, MOVEFILE_COPY_ALLOWED);
  }
  if (what == "space") {
    HostSpace s;
    if (!SpaceOfHost(place, &s)) return 0;
    answer->assign(reinterpret_cast<const char*>(&s), sizeof s);
    return 1;
  }
  if (what == "list") {
    std::vector<HostEntry> all;
    if (!ListHost(place, &all)) return 0;
    for (const HostEntry& e : all) *answer += std::to_string(e.attributes) + " " + Bytes(e.name) + std::string(2, '\0');
    return 1;
  }
  SetLastError(ERROR_INVALID_PARAMETER);
  return 0;
}

DWORD WINAPI Serve(void* connection) {
  HANDLE pipe = connection;
  ULONG id = 0;
  BOOL ours = FALSE;
  HANDLE process = GetNamedPipeClientProcessId(pipe, &id)
                       ? OpenProcess(PROCESS_DUP_HANDLE | PROCESS_QUERY_LIMITED_INFORMATION, FALSE, id) : nullptr;
  uint32_t count = 0, size = 0, all = 0;
  std::vector<std::string> words;
  bool good = process && IsProcessInJob(process, g_job, &ours) && ours && ReadAll(pipe, &count, 4) && count > 0 && count <= 64;
  for (uint32_t i = 0; good && i < count; i++) {
    good = ReadAll(pipe, &size, 4) && size <= kMostAsked && (all += size) <= kMostAsked;
    if (!good) break;
    words.emplace_back(size, 0);
    good = ReadAll(pipe, words.back().data(), size);
  }
  if (good && words[0] == "camera" && words.size() == 2) {
    LendCamera(words[1], pipe);
  } else if (good && words[0] == "microphone" && words.size() == 2) {
    LendMicrophone(words[1], pipe);
  } else if (good && words[0] == "proxied" && words.size() == 3) {
    // A connection to the proxy of Windows on this computer: the box itself is not let there.
    Reply r = {};
    const uint64_t s = ProxyHere(atoi(words[1].c_str()), words[2]);
    HANDLE theirs = nullptr;
    if (s != UINT64_MAX) {
      if (DuplicateHandle(GetCurrentProcess(), reinterpret_cast<HANDLE>(s), process, &theirs, 0, FALSE, DUPLICATE_SAME_ACCESS)) r.handle = reinterpret_cast<uint64_t>(theirs);
      closesocket(static_cast<SOCKET>(s));  // (the connection goes on as long as the box has it)
    }
    WriteAll(pipe, &r, sizeof r);
    FlushFileBuffers(pipe);
  } else if (good) {
    Reply r = {};
    std::string answer;
    HANDLE handle = nullptr;
    SetLastError(0);
    if (words[0] == "cameras" && words.size() == 2) {
      answer = CameraLines(words[1]);
    } else if (words[0] == "copy") {
      const HANDLE memory = OpenProcess(PROCESS_VM_READ, FALSE, id);
      r.result = memory ? CopyOutside(words, memory, &answer) : -kEPERM;
      if (memory) CloseHandle(memory);
    } else r.result = words[0] == "files" ? Files(words, &handle, &answer) : ShellAnswers(words, &answer);
    r.error = GetLastError();
    if (handle) {
      HANDLE theirs = nullptr;
      if (DuplicateHandle(GetCurrentProcess(), handle, process, &theirs, 0, FALSE, DUPLICATE_SAME_ACCESS | DUPLICATE_CLOSE_SOURCE)) {
        r.handle = reinterpret_cast<uint64_t>(theirs);
      } else {
        r.result = 0;
      }
    }
    r.size = static_cast<uint32_t>(answer.size());
    WriteAll(pipe, &r, sizeof r) && WriteAll(pipe, answer.data(), answer.size());
    FlushFileBuffers(pipe);
  }
  if (process) CloseHandle(process);
  DisconnectNamedPipe(pipe);
  CloseHandle(pipe);
  return 0;
}

struct Listener {
  std::wstring name;
  SECURITY_ATTRIBUTES rights;
  HANDLE first;
};

HANDLE NewPipe(const Listener& l, DWORD more) {
  return CreateNamedPipeW(l.name.c_str(), PIPE_ACCESS_DUPLEX | more, PIPE_TYPE_BYTE | PIPE_WAIT | PIPE_REJECT_REMOTE_CLIENTS,
                          PIPE_UNLIMITED_INSTANCES, 65536, 65536, 0, const_cast<SECURITY_ATTRIBUTES*>(&l.rights));
}

DWORD WINAPI Listen(void* data) {
  Listener* l = static_cast<Listener*>(data);
  for (HANDLE pipe = l->first;;) {
    if (!ConnectNamedPipe(pipe, nullptr) && GetLastError() != ERROR_PIPE_CONNECTED) {
      Log("the pipe of the box: error %lu", GetLastError());
      return 1;
    }
    HANDLE next = NewPipe(*l, 0), thread = CreateThread(nullptr, 1 << 20, Serve, pipe, 0, nullptr);
    if (thread) CloseHandle(thread);
    if (next == INVALID_HANDLE_VALUE) {
      Log("another pipe for the box: error %lu", GetLastError());
      return 1;
    }
    pipe = next;
  }
}

// The app that this command line opens, if it goes in a box: a package in a window.  Not a
// file, which is installed first, and not the home screen, which installs and removes apps.
std::string AppOf(int count, wchar_t** words) {
  bool window = false, engine = false;
  for (int i = 3; i < count; i++) {
    const std::wstring word = words[i];
    if (word == L"engine.Main") {
      engine = true;
    } else if (!engine) {
      continue;
    } else if (word == L"--window") {
      window = true;
    } else if (word.compare(0, 2, L"--") != 0) {
      if (!window || word.find_first_of(L"/\\:") != std::wstring::npos || word == L"engine.home") return "";
      std::string app;
      for (wchar_t c : word) app += static_cast<char>(c < 128 ? c : '/');
      return app.size() <= 200 && app.find_first_of("/|") == std::string::npos && app.find("..") == std::string::npos ? app : "";
    }
  }
  return "";
}

}  // namespace

std::wstring NameOfPhone() { return Phone(); }
PSID SidOfPhone() { return Capability(Phone()); }
PSID SidOfApp(const std::string& app) {
  Identities who;
  return Identify(app, &who) ? who.app : nullptr;
}

// ---------------------------------------------------------------- inside
bool Boxed() { return !g_pipe.empty(); }

HANDLE CallOutside(const std::vector<std::string>& words) {
  HANDLE pipe = INVALID_HANDLE_VALUE;
  for (int i = 0; i < 100 && pipe == INVALID_HANDLE_VALUE; i++) {
    pipe = CreateFileW(g_pipe.c_str(), GENERIC_READ | GENERIC_WRITE, 0, nullptr, OPEN_EXISTING, 0, nullptr);
    if (pipe == INVALID_HANDLE_VALUE && GetLastError() == ERROR_PIPE_BUSY) WaitNamedPipeW(g_pipe.c_str(), 100);
    else if (pipe == INVALID_HANDLE_VALUE) break;
  }
  if (pipe == INVALID_HANDLE_VALUE) {
    Log("nobody outside of the box answers: error %lu", GetLastError());
    return pipe;
  }
  std::string text;
  const auto number = [&text](uint32_t n) { text.append(reinterpret_cast<const char*>(&n), 4); };
  number(static_cast<uint32_t>(words.size()));
  for (const std::string& w : words) {
    number(static_cast<uint32_t>(w.size()));
    text += w;
  }
  if (WriteAll(pipe, text.data(), text.size())) return pipe;
  CloseHandle(pipe);
  return INVALID_HANDLE_VALUE;
}

int64_t AskOutside(const std::vector<std::string>& words, std::string* answer, HANDLE* handle) {
  if (answer) answer->clear();
  HANDLE pipe = CallOutside(words);
  if (pipe == INVALID_HANDLE_VALUE) return -kEIO;
  Reply r;
  std::string back;
  bool good = ReadAll(pipe, &r, sizeof r);
  if (good) {
    back.resize(r.size);
    good = ReadAll(pipe, back.data(), back.size());
  }
  CloseHandle(pipe);
  if (!good) return -kEIO;
  if (answer) *answer = std::move(back);
  if (handle) *handle = reinterpret_cast<HANDLE>(r.handle);
  SetLastError(r.error);
  return r.result;
}

// Windows' functions for files.  In a box, those of the person are reached through the
// process outside; for all others the function itself is called.
static bool Outside(const std::wstring& place) {
  if (!Boxed()) return false;
  const std::wstring& root = HostRoot();
  return _wcsnicmp(place.c_str(), root.c_str(), root.size()) != 0;
}

// The shared storage: what Windows refuses this box the process outside may do, if the person allowed it.
static bool InStorage(const std::wstring& place) {
  static const std::wstring storage = PlaceOf(kStorage);
  return _wcsnicmp(place.c_str(), storage.c_str(), storage.size()) == 0 && (place.size() == storage.size() || place[storage.size()] == L'\\');
}
static bool Refused(const std::wstring& place) { return Boxed() && GetLastError() == ERROR_ACCESS_DENIED && InStorage(place); }

HANDLE OpenHost(const std::wstring& place, DWORD access, DWORD share, DWORD how, DWORD flags) {
  if (!Outside(place)) {
    const HANDLE h = CreateFileW(place.c_str(), access, share, nullptr, how, flags, nullptr);
    if (h != INVALID_HANDLE_VALUE || !Refused(place)) return h;
  }
  HANDLE h = nullptr;
  const int64_t done = AskOutside({"files", "open", Bytes(place), std::to_string(access), std::to_string(share), std::to_string(how),
                                   std::to_string(flags)}, nullptr, &h);
  return done == 1 && h ? h : INVALID_HANDLE_VALUE;
}
DWORD HostAttributes(const std::wstring& place) {
  if (!Outside(place)) return GetFileAttributesW(place.c_str());
  std::string answer;
  return AskOutside({"files", "attributes", Bytes(place)}, &answer) == 1 ? static_cast<DWORD>(strtoul(answer.c_str(), nullptr, 10))
                                                                      : INVALID_FILE_ATTRIBUTES;
}
bool SetHostAttributes(const std::wstring& place, DWORD attributes) {
  if (!Outside(place)) {
    const bool done = SetFileAttributesW(place.c_str(), attributes);
    if (done || !Refused(place)) return done;
  }
  return AskOutside({"files", "set", Bytes(place), std::to_string(attributes)}) == 1;
}
bool DeleteHost(const std::wstring& place) {
  if (!Outside(place)) {
    const bool done = DeleteFileW(place.c_str());
    if (done || !Refused(place)) return done;
  }
  return AskOutside({"files", "delete", Bytes(place)}) == 1;
}
bool MakeHostFolder(const std::wstring& place) {
  if (!Outside(place)) {
    const bool done = CreateDirectoryW(place.c_str(), nullptr);
    if (done || !Refused(place)) return done;
  }
  return AskOutside({"files", "folder", Bytes(place)}) == 1;
}
bool RemoveHostFolder(const std::wstring& place) {
  if (!Outside(place)) {
    const bool done = RemoveDirectoryW(place.c_str());
    if (done || !Refused(place)) return done;
  }
  return AskOutside({"files", "away", Bytes(place)}) == 1;
}
bool MoveHost(const std::wstring& from, const std::wstring& to) {
  const bool a = Outside(from), b = Outside(to);
  if (!a && !b) {
    if (MoveAs(from, to, 0)) return true;
    if (!Refused(from) && !Refused(to)) return false;
  }
  // (Also between the shared storage and what only the app has: they are two disks of a phone.)
  if (a != b || (!a && InStorage(from) != InStorage(to))) {
    SetLastError(ERROR_NOT_SAME_DEVICE);  // the program copies then, as between two disks of a phone
    return false;
  }
  return AskOutside({"files", "move", Bytes(from), Bytes(to)}) == 1;
}
bool SpaceOfHost(const std::wstring& place, HostSpace* out) {
  if (Outside(place)) {
    std::string answer;
    if (AskOutside({"files", "space", Bytes(place)}, &answer) != 1 || answer.size() != sizeof *out) return false;
    memcpy(out, answer.data(), sizeof *out);
    return true;
  }
  // (Windows wants a folder.)
  const DWORD what = GetFileAttributesW(place.c_str());
  if (what == INVALID_FILE_ATTRIBUTES) return false;
  const std::wstring folder = what & FILE_ATTRIBUTE_DIRECTORY ? place + L"\\" : place.substr(0, place.find_last_of(L'\\') + 1);
  ULARGE_INTEGER mine, all, free;
  if (!GetDiskFreeSpaceExW(folder.c_str(), &mine, &all, &free)) return false;
  *out = {all.QuadPart, free.QuadPart, mine.QuadPart};
  return true;
}
bool ListHost(const std::wstring& place, std::vector<HostEntry>* out) {
  if (!Outside(place)) {
    WIN32_FIND_DATAW d;
    HANDLE h = FindFirstFileW((place + L"\\*").c_str(), &d);
    if (h == INVALID_HANDLE_VALUE) return false;
    do {
      out->push_back({d.cFileName, d.dwFileAttributes});
    } while (FindNextFileW(h, &d));
    FindClose(h);
    return true;
  }
  std::string answer;
  if (AskOutside({"files", "list", Bytes(place)}, &answer) != 1) return false;
  for (size_t at = 0; at < answer.size();) {
    const size_t space = answer.find(' ', at);
    if (space == std::string::npos) break;
    const DWORD attributes = static_cast<DWORD>(strtoul(answer.c_str() + at, nullptr, 10));
    std::wstring name;
    for (at = space + 1; at + 1 < answer.size(); at += 2) {
      wchar_t c;
      memcpy(&c, answer.data() + at, 2);
      if (c == 0) break;
      name += c;
    }
    at += 2;
    out->push_back({name, attributes});
  }
  return true;
}

// Files that nobody else shall see, such as memory with a name.
std::wstring TemporaryFolder() {
  if (Boxed()) return HostRoot() + L"\\data\\system\\boxes\\" + std::wstring(OnlyApp().begin(), OnlyApp().end()) + L"\\";
  wchar_t folder[MAX_PATH + 1];
  const DWORD n = GetTempPathW(MAX_PATH, folder);
  return std::wstring(folder, n <= MAX_PATH ? n : 0);
}

// ---------------------------------------------------------------- outside
std::wstring NameOfBox(const std::string& app) { return BoxName(app); }

static bool ForgetProfile(const std::wstring& name) {
  using Delete = HRESULT(WINAPI*)(PCWSTR);
  static const auto forget = From<Delete>(L"userenv.dll", "DeleteAppContainerProfile");
  const HRESULT e = forget ? forget(name.c_str()) : E_NOTIMPL;
  if (FAILED(e)) Log("the box %ls stays: %lx", name.c_str(), static_cast<unsigned long>(e));
  return SUCCEEDED(e);
}
bool ForgetBox(const std::string& app) {
  const bool messages = ForgetMessages(BoxName(app));
  return ForgetProfile(BoxName(app)) && messages;
}

int ForgetBoxes() {
  wchar_t local[32768];
  const DWORD n = GetEnvironmentVariableW(L"LOCALAPPDATA", local, 32768);
  if (n == 0 || n >= 32768) return 1;
  int failed = 0;
  for (const std::wstring& name : MessageNames(Phone() + L".")) failed += !ForgetMessages(name);
  WIN32_FIND_DATAW d;
  HANDLE h = FindFirstFileW((std::wstring(local) + L"\\Packages\\" + Phone() + L".*").c_str(), &d);
  if (h == INVALID_HANDLE_VALUE) return failed != 0;
  std::vector<std::wstring> all;
  do {
    all.push_back(d.cFileName);
  } while (FindNextFileW(h, &d));
  FindClose(h);
  for (const std::wstring& name : all) failed += !ForgetProfile(name);
  return failed != 0;
}

bool OfBox(HWND window) {
  DWORD id = 0;
  BOOL ours = FALSE;
  GetWindowThreadProcessId(window, &id);
  HANDLE process = id ? OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, FALSE, id) : nullptr;
  if (process) {
    IsProcessInJob(process, g_job, &ours);
    CloseHandle(process);
  }
  return ours;
}

static bool StartInBox(const std::string& app, DWORD* code);

bool RunInBox(int count, wchar_t** words, DWORD* code) {
  wchar_t name[512] = L"";
  if (GetEnvironmentVariableW(kPipeVariable, name, 512)) {
    // (Programs that the app starts are in its box too.)
    const std::wstring both = name;
    const size_t end = both.find(L'|');
    g_pipe = both.substr(end + 1);
    SeeOnly(std::string(both.begin(), both.begin() + end));
    return false;
  }
  const std::string app = AppOf(count, words);
  if (app.empty() || GetEnvironmentVariableW(L"ENGINE_NO_BOX", nullptr, 0) != 0) return false;
  AddWindowsRoots();  // (its lists of certificates are not for boxes to change)
  if (StartInBox(app, code)) return true;
  // An app without a box can do all that the person can, and so only the person decides it.
  if (ShellAsksWithoutBox(app)) return false;
  *code = 1;
  return true;
}

// False: Windows gives no box, and the app has not started.
static bool StartInBox(const std::string& app, DWORD* code) {
  Identities who;
  if (!Identify(app, &who)) {
    Log("no box: this Windows has none");
    return false;
  }
  HANDLE one = CreateMutexW(nullptr, FALSE, (L"Local\\android-run boxes " + Number(Hash(HostRoot()))).c_str());
  WaitForSingleObject(one, 60000);
  const bool ready = OpenFolders(who) && OwnFolders(who, app);
  ReleaseMutex(one);
  CloseHandle(one);
  if (!ready) return false;

  // Only this box, and the person, may connect.  (A box is of low integrity.)
  LPWSTR sid = nullptr;
  PSECURITY_DESCRIPTOR rights = nullptr;
  uint64_t random[2];
  FileRef source;
  if (OpenPath(-100, "/dev/urandom", 0, 0, &source) != 0 || source->Read(random, sizeof random, 0) != sizeof random) return false;
  if (!ConvertSidToStringSidW(who.app, &sid) ||
      !ConvertStringSecurityDescriptorToSecurityDescriptorW((L"D:P(A;;GA;;;OW)(A;;GRGW;;;" + std::wstring(sid) + L")S:(ML;;NW;;;LW)").c_str(),
                                                            SDDL_REVISION_1, &rights, nullptr)) {
    Log("no box: the rights of its pipe: error %lu", GetLastError());
    return false;
  }
  Listener* l = new Listener{L"\\\\.\\pipe\\androidEngine-" + Number(random[0]) + Number(random[1]), {sizeof(SECURITY_ATTRIBUTES), rights, FALSE}, nullptr};
  l->first = NewPipe(*l, FILE_FLAG_FIRST_PIPE_INSTANCE);
  if (l->first == INVALID_HANDLE_VALUE) {
    Log("no box: its pipe: error %lu", GetLastError());
    return false;
  }

  // It ends with this process, and nothing of it stays behind.
  g_job = CreateJobObjectW(nullptr, nullptr);
  JOBOBJECT_EXTENDED_LIMIT_INFORMATION limit = {};
  limit.BasicLimitInformation.LimitFlags = JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE;
  SetInformationJobObject(g_job, JobObjectExtendedLimitInformation, &limit, sizeof limit);

  SECURITY_CAPABILITIES box = {who.app, who.capabilities.data(), static_cast<DWORD>(who.capabilities.size()), 0};
  STARTUPINFOEXW info = {};
  info.StartupInfo.cb = sizeof info;
  std::vector<HANDLE> theirs;
  const HANDLE me = GetCurrentProcess();
  HANDLE* const slots[] = {&info.StartupInfo.hStdInput, &info.StartupInfo.hStdOutput, &info.StartupInfo.hStdError};
  const DWORD kinds[] = {STD_INPUT_HANDLE, STD_OUTPUT_HANDLE, STD_ERROR_HANDLE};
  for (int i = 0; i < 3; i++) {
    HANDLE h = GetStdHandle(kinds[i]);
    if (h == nullptr || h == INVALID_HANDLE_VALUE || GetFileType(h) == FILE_TYPE_CHAR) continue;  // (a console is not for boxes)
    if (DuplicateHandle(me, h, me, slots[i], 0, TRUE, DUPLICATE_SAME_ACCESS)) theirs.push_back(*slots[i]);
  }
  if (!theirs.empty()) info.StartupInfo.dwFlags = STARTF_USESTDHANDLES;
  SIZE_T size = 0;
  InitializeProcThreadAttributeList(nullptr, 2, 0, &size);
  std::vector<char> attributes(size);
  info.lpAttributeList = reinterpret_cast<LPPROC_THREAD_ATTRIBUTE_LIST>(attributes.data());
  InitializeProcThreadAttributeList(info.lpAttributeList, 2, 0, &size);
  UpdateProcThreadAttribute(info.lpAttributeList, 0, PROC_THREAD_ATTRIBUTE_SECURITY_CAPABILITIES, &box, sizeof box, nullptr, nullptr);
  if (!theirs.empty()) {
    UpdateProcThreadAttribute(info.lpAttributeList, 0, PROC_THREAD_ATTRIBUTE_HANDLE_LIST, theirs.data(), theirs.size() * sizeof(HANDLE),
                              nullptr, nullptr);
  }
  SetEnvironmentVariableW(kPipeVariable, (std::wstring(app.begin(), app.end()) + L"|" + l->name).c_str());
  wchar_t own[32768];
  GetModuleFileNameW(nullptr, own, 32768);
  std::wstring line = GetCommandLineW();
  PROCESS_INFORMATION made = {};
  ShellServes(app);
  ServeShared(app, who.app);
  const bool good = CreateProcessW(own, line.data(), RightsOfFamily(who.app), nullptr, !theirs.empty(),
                                   EXTENDED_STARTUPINFO_PRESENT | CREATE_SUSPENDED | CREATE_NO_WINDOW, nullptr, HostRoot().substr(HostRoot().compare(0, 8, L"\\\\?\\UNC\\") == 0 ? 0 : 4).c_str(),
                                   &info.StartupInfo, &made);
  const DWORD error = GetLastError();
  SetEnvironmentVariableW(kPipeVariable, nullptr);  // (what this process starts is not in the box)
  DeleteProcThreadAttributeList(info.lpAttributeList);
  for (HANDLE h : theirs) CloseHandle(h);
  if (!good || !AssignProcessToJobObject(g_job, made.hProcess)) {
    Die("the box of %s cannot start: error %lu", app.c_str(), good ? GetLastError() : error);
  }
  CloseHandle(CreateThread(nullptr, 1 << 20, Listen, l, 0, nullptr));
  AllowSetForegroundWindow(made.dwProcessId);
  if (g_verbose) Log("%s runs in a box, process %lu", app.c_str(), made.dwProcessId);
  ResumeThread(made.hThread);
  CloseHandle(made.hThread);
  WaitForSingleObject(made.hProcess, INFINITE);
  GetExitCodeProcess(made.hProcess, code);
  ShellEnds();
  PlanWakes();  // (also after a crash)
  return true;
}
