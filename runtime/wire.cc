// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// Open files that several processes of an app have.  In Linux they are in the kernel, and a
// process can give one to another.  Here each is in the memory of the process that made it:
//   - a file of Windows, also one in memory, is given as it is;
//   - of any other one (a socket, a pipe, the calls of binder) the other process gets a Remote.
//     What is done with that is asked of the process that has the file, which also tells
//     whenever there is something new.
//
// Each process has a pipe of Windows with its number in its name.  A thread that asks takes a
// connection to it, writes a question and reads the answer; no question waits for something
// to happen.  When a process ends, others let go what it had of theirs, as Linux does, and
// what they had of it has ended.
#include "engine.h"

#include <sddl.h>
#include <string.h>

#include <algorithm>
#include <deque>

void Packet::Put(const void* data, size_t size) { bytes.append(static_cast<const char*>(data), size); }
void Packet::PutText(const std::string& text) {
  Put(static_cast<uint32_t>(text.size()));
  Put(text.data(), text.size());
}
bool Packet::Get(void* data, size_t size) {
  if (size > bytes.size() - at) {
    good = false;
    memset(data, 0, size);
    return false;
  }
  memcpy(data, bytes.data() + at, size);
  at += size;
  return true;
}
std::string Packet::GetText() {
  const uint32_t size = Get<uint32_t>();
  if (size > bytes.size() - at) {
    good = false;
    return "";
  }
  at += size;
  return bytes.substr(at - size, size);
}
FileRef Packet::GetFile() { return file < files.size() ? files[file++] : nullptr; }

namespace {

thread_local bool t_serves;
constexpr int kAnything = 0xFFFF;  // for Poll

struct Peer {
  DWORD host = 0;
  HANDLE process = nullptr, wait = nullptr;
  SRWLOCK lock = SRWLOCK_INIT;
  std::vector<HANDLE> idle;  // connections that nobody uses now
};

struct Export {
  FileRef file;
  SRWLOCK lock = SRWLOCK_INIT;  // one question after the other, so that the news have an order
  std::map<DWORD, int> holders;  // under g_lock
  int mask = 0;  // what all of them have been told
  uint64_t moves = 0, version = 0;
  bool uneven = false;  // one of them has heard something else since
};

SRWLOCK g_lock = SRWLOCK_INIT;  // of what follows; nothing is asked or closed under it
std::map<DWORD, std::shared_ptr<Peer>> g_peers;
std::map<uint64_t, std::shared_ptr<Export>> g_exports;
std::map<File*, uint64_t> g_numbers;
uint64_t g_last;
std::map<std::pair<DWORD, uint64_t>, std::shared_ptr<RemoteState>> g_remotes;
struct Dropped {
  DWORD host;
  uint64_t id;
};
std::deque<Dropped> g_dropped;  // the thread that tells news does it

struct Wired {  // how an open file goes over the pipe; its path follows
  uint32_t kind;   // 0: none, 1: a handle of Windows, 2: a Remote
  uint32_t owner;
  uint64_t id;     // or the handle
  int32_t sort, flags, seals, mask;
  uint64_t moves, version, position;
  uint32_t path;
  uint32_t unused;
};
struct Head {
  uint32_t size, files;
};
constexpr uint32_t kMost = 64 << 20;

std::wstring PipeName(DWORD host) { return L"\\\\.\\pipe\\LOCAL\\engine-wire-" + std::to_wstring(host); }

void CloseExport(uint64_t id, DWORD holder, int count) {  // count 0: all that it has
  std::shared_ptr<Export> last;  // let go after the lock
  Lock lock(&g_lock);
  const auto it = g_exports.find(id);
  if (it == g_exports.end()) return;
  const auto who = it->second->holders.find(holder);
  if (who == it->second->holders.end()) return;
  if (count == 0 || (who->second -= count) <= 0) it->second->holders.erase(who);
  if (!it->second->holders.empty()) return;
  last = it->second;
  g_numbers.erase(last->file.get());
  g_exports.erase(it);
}

void CALLBACK PeerGone(void* number, BOOLEAN) {
  const DWORD host = static_cast<DWORD>(reinterpret_cast<uintptr_t>(number));
  std::shared_ptr<Peer> peer;
  std::vector<uint64_t> held;
  {
    Lock lock(&g_lock);
    const auto it = g_peers.find(host);
    if (it != g_peers.end()) {
      peer = it->second;
      g_peers.erase(it);
    }
    for (const auto& [id, e] : g_exports) {
      if (e->holders.count(host)) held.push_back(id);
    }
    for (auto it = g_remotes.lower_bound({host, 0}); it != g_remotes.end() && it->first.first == host;) {
      it->second->gone = true;
      it = g_remotes.erase(it);
    }
  }
  if (g_verbose) Log("process %lu of this app has ended", host);
  for (uint64_t id : held) CloseExport(id, host, 0);
  if (peer) {
    Lock lock(&peer->lock);
    for (HANDLE h : peer->idle) CloseHandle(h);
    peer->idle.clear();
    CloseHandle(peer->process);  // (its wait is over; Windows keeps the little that it needs)
    peer->process = nullptr;
  }
  FileChanged();
}

std::shared_ptr<Peer> PeerOf(DWORD host) {
  {
    Lock lock(&g_lock);
    const auto it = g_peers.find(host);
    if (it != g_peers.end()) return it->second;
  }
  auto peer = std::make_shared<Peer>();
  peer->host = host;
  peer->process = OpenProcess(PROCESS_DUP_HANDLE | SYNCHRONIZE, FALSE, host);
  if (peer->process == nullptr) {
    if (GetLastError() != ERROR_INVALID_PARAMETER) Log("process %lu of this app is closed to us: error %lu", host, GetLastError());
    return nullptr;
  }
  {
    Lock lock(&g_lock);
    const auto [it, first] = g_peers.emplace(host, peer);
    if (!first) {
      CloseHandle(peer->process);
      return it->second;
    }
  }
  RegisterWaitForSingleObject(&peer->wait, peer->process, PeerGone, reinterpret_cast<void*>(static_cast<uintptr_t>(host)), INFINITE,
                              WT_EXECUTEONLYONCE);
  return peer;
}

enum : uint32_t { kRead = 1, kWrite, kStat, kDrop, kLend, kNews, kBinder, kOfItsSort };

Wired Pack(const FileRef& file, Peer* to) {
  Wired w = {};
  if (file == nullptr) return w;
  w.flags = file->flags;
  w.seals = file->seals;
  w.path = static_cast<uint32_t>(file->path.size());
  if (const HANDLE handle = file->Handle()) {
    HANDLE theirs = nullptr;
    if (!DuplicateHandle(GetCurrentProcess(), handle, to->process, &theirs, 0, FALSE, DUPLICATE_SAME_ACCESS)) {
      Log("%s cannot go to process %lu: error %lu", file->path.c_str(), to->host, GetLastError());
      return {};
    }
    w.kind = 1;
    w.id = reinterpret_cast<uint64_t>(theirs);
    const int64_t position = file->Seek(0, 1);
    w.position = position > 0 ? position : 0;
    return w;
  }
  w.kind = 2;
  if (RemoteState* r = file->Elsewhere()) {
    w.owner = r->host;
    w.id = r->id;
    w.sort = r->sort;
    if (r->host != to->host) {  // to a third one: the owner must know of it before we let go
      Packet question, answer;
      question.Put(kLend);
      question.Put(r->id);
      question.Put(to->host);
      if (!AskProcess(r->host, question, &answer)) return {};
    }
    Lock lock(&g_lock);
    w.mask = r->mask;
    w.moves = r->moves;
    w.version = r->version;
    return w;
  }
  std::shared_ptr<Export> e;
  {
    Lock lock(&g_lock);
    uint64_t& id = g_numbers[file.get()];
    if (id == 0) {
      id = ++g_last;
      g_exports[id] = std::make_shared<Export>();
      g_exports[id]->file = file;
    }
    e = g_exports[id];
    e->holders[to->host]++;
    w.id = id;
  }
  Lock lock(&e->lock);
  w.owner = GetCurrentProcessId();
  w.sort = file->Sort();
  w.mask = file->Poll(kAnything);
  w.moves = file->Moves();
  w.version = ++e->version;
  e->uneven |= w.mask != e->mask || w.moves != e->moves;
  return w;
}

class RemoteFile : public File {
 public:
  explicit RemoteFile(RemoteLink link) : link_(std::move(link)) {}
  RemoteState* Elsewhere() override { return link_.get(); }
  int64_t Read(void* data, uint64_t size, int64_t offset) override {
    size = std::min<uint64_t>(size, 1 << 20);
    return link_.Until(1, !(flags & kNonBlock), [&]() -> int64_t {
      Packet question, answer;
      question.Put(kRead);
      question.Put(link_->id);
      question.Put(size);
      question.Put(offset);
      const int64_t n = link_.Ask(question, &answer);
      if (n > 0 && !answer.Get(data, std::min<uint64_t>(n, size))) return -kEIO;
      return n;
    }, 0);
  }
  int64_t Write(const void* data, uint64_t size, int64_t offset) override {
    size = std::min<uint64_t>(size, 1 << 20);
    return link_.Until(4, !(flags & kNonBlock), [&]() -> int64_t {
      Packet question, answer;
      question.Put(kWrite);
      question.Put(link_->id);
      question.Put(size);
      question.Put(offset);
      question.Put(data, size);
      return link_.Ask(question, &answer);
    }, -kEPIPE);
  }
  int64_t GetStat(Stat* out) override {
    Packet question, answer;
    question.Put(kStat);
    question.Put(link_->id);
    const int64_t e = link_.Ask(question, &answer);
    if (e == 0) *out = answer.Get<Stat>();
    return e;
  }
  int Poll(int events) override { return link_.Mask() & (events | 0x18); }

 private:
  static constexpr int kNonBlock = 04000;
  RemoteLink link_;
};

FileRef Unpack(const Wired& w, const std::string& path) {
  FileRef file;
  if (w.kind == 1) {
    file = FromHandle(reinterpret_cast<HANDLE>(w.id));
    if (w.position) file->Seek(static_cast<int64_t>(w.position), 0);
  } else if (w.kind == 2 && w.owner == GetCurrentProcessId()) {
    Lock lock(&g_lock);
    const auto it = g_exports.find(w.id);
    return it == g_exports.end() ? nullptr : it->second->file;
  } else if (w.kind == 2) {
    if (PeerOf(w.owner) == nullptr) return nullptr;
    RemoteLink link;
    {
      Lock lock(&g_lock);
      std::shared_ptr<RemoteState>& r = g_remotes[{w.owner, w.id}];  // (news may have come before it)
      if (r == nullptr) r = std::make_shared<RemoteState>();
      r->host = w.owner;
      r->id = w.id;
      r->sort = w.sort;
      if (w.version > r->version) {
        r->mask = w.mask;
        r->moves = w.moves;
        r->version = w.version;
      }
      r->links++;
      link = RemoteLink(r);
    }
    file = w.sort == File::kSocket ? NewRemoteSocket(std::move(link)) : w.sort == File::kBinder ? NewRemoteBinder(std::move(link))
                                                                                             : std::make_shared<RemoteFile>(std::move(link));
  }
  if (file) {
    file->path = path;
    file->flags = w.flags;
    file->seals = w.seals;
  }
  return file;
}

bool SendPacket(HANDLE pipe, Peer* to, const Packet& p) {
  const Head head = {static_cast<uint32_t>(p.bytes.size()), static_cast<uint32_t>(p.files.size())};
  std::string all(reinterpret_cast<const char*>(&head), sizeof head);
  all += p.bytes;
  for (const FileRef& f : p.files) {
    const Wired w = Pack(f, to);
    all.append(reinterpret_cast<const char*>(&w), sizeof w);
    if (w.path) all += f->path;
  }
  return WriteAll(pipe, all.data(), all.size());
}

bool ReceivePacket(HANDLE pipe, Packet* p) {
  Head head;
  if (!ReadAll(pipe, &head, sizeof head) || head.size > kMost || head.files > 4096) return false;
  p->bytes.resize(head.size);
  if (head.size && !ReadAll(pipe, p->bytes.data(), head.size)) return false;
  for (uint32_t i = 0; i < head.files; i++) {
    Wired w;
    if (!ReadAll(pipe, &w, sizeof w) || w.path > 65536) return false;
    std::string path(w.path, 0);
    if (w.path && !ReadAll(pipe, path.data(), w.path)) return false;
    p->files.push_back(Unpack(w, path));
  }
  return true;
}

// The news of an export for one that has it, in the order in which they happened.  Under its lock.
void PutNews(Export* e, Packet* to) {
  const int mask = e->file->Poll(kAnything);
  const uint64_t moves = e->file->Moves();
  e->uneven |= mask != e->mask || moves != e->moves;
  to->Put(mask);
  to->Put(moves);
  to->Put(++e->version);
}

bool TakeNews(RemoteState* r, Packet* from) {  // under g_lock; whether there are any
  const int mask = from->Get<int>();
  const uint64_t moves = from->Get<uint64_t>(), version = from->Get<uint64_t>();
  if (!from->good || version <= r->version) return false;
  const bool other = mask != r->mask || moves != r->moves;
  r->mask = mask;
  r->moves = moves;
  r->version = version;
  return other;
}

void Answer(DWORD who, Packet& question, Packet* answer) {
  const uint32_t what = question.Get<uint32_t>();
  const uint64_t id = question.Get<uint64_t>();
  if (what == kDrop) {
    CloseExport(id, who, 1);
    return;
  }
  if (what == kNews) {
    {
      Lock lock(&g_lock);
      std::shared_ptr<RemoteState>& r = g_remotes[{who, id}];
      if (r == nullptr) r = std::make_shared<RemoteState>();
      TakeNews(r.get(), &question);
    }
    FileChanged();
    return;
  }
  if (what == kBinder) {
    answer->files.push_back(NewBinderFor(question.Get<int>()));
    return;
  }
  std::shared_ptr<Export> e;
  {
    Lock lock(&g_lock);
    const auto it = g_exports.find(id);
    if (it != g_exports.end()) e = it->second;
    if (e && what == kLend) {
      e->holders[question.Get<DWORD>()]++;
      return;
    }
  }
  if (e == nullptr) {
    answer->Put<int64_t>(-kEBADF);
    return;
  }
  Lock lock(&e->lock);
  int64_t result = -kEINVAL;
  Packet more;
  if (what == kRead) {
    const uint64_t size = std::min<uint64_t>(question.Get<uint64_t>(), 1 << 20);
    const int64_t offset = question.Get<int64_t>();
    more.bytes.resize(size);
    result = e->file->Read(more.bytes.data(), size, offset);
    more.bytes.resize(result > 0 ? result : 0);
  } else if (what == kWrite) {
    const uint64_t size = question.Get<uint64_t>();
    const int64_t offset = question.Get<int64_t>();
    if (size <= question.bytes.size() - question.at) result = e->file->Write(question.bytes.data() + question.at, size, offset);
  } else if (what == kStat) {
    Stat stat;
    result = e->file->GetStat(&stat);
    if (result == 0) more.Put(stat);
  } else if (what == kOfItsSort) {
    result = e->file->Sort() == File::kSocket   ? AnswerSocket(e->file.get(), question, &more)
             : e->file->Sort() == File::kBinder ? AnswerBinder(e->file.get(), question, &more)
                                                : -kEINVAL;
  }
  answer->Put(result);
  PutNews(e.get(), answer);
  answer->bytes += more.bytes;
  answer->files = std::move(more.files);
}

DWORD WINAPI Serve(void* connection) {
  const HANDLE pipe = connection;
  t_serves = true;
  DWORD host = 0;
  std::shared_ptr<Peer> peer;
  if (ReadAll(pipe, &host, sizeof host)) peer = PeerOf(host);
  while (peer) {
    Packet question, answer;
    if (!ReceivePacket(pipe, &question)) break;
    Answer(host, question, &answer);
    if (!SendPacket(pipe, peer.get(), answer)) break;
    // What was given to it stays ours until it has it.
    char got;
    if (!answer.files.empty() && !ReadAll(pipe, &got, 1)) break;
  }
  CloseHandle(pipe);
  return 0;
}

HANDLE NewPipe(DWORD more) {
  return CreateNamedPipeW(PipeName(GetCurrentProcessId()).c_str(), PIPE_ACCESS_DUPLEX | more,
                          PIPE_TYPE_BYTE | PIPE_WAIT | PIPE_REJECT_REMOTE_CLIENTS, PIPE_UNLIMITED_INSTANCES, 65536, 65536, 0, FamilyRights());
}

DWORD WINAPI Listen(void* first) {
  HANDLE pipe = first;
  for (;;) {
    if (!ConnectNamedPipe(pipe, nullptr) && GetLastError() != ERROR_PIPE_CONNECTED) {
      DisconnectNamedPipe(pipe);
      continue;
    }
    const HANDLE next = NewPipe(0);
    const HANDLE thread = CreateThread(nullptr, 256 << 10, Serve, pipe, STACK_SIZE_PARAM_IS_A_RESERVATION, nullptr);
    if (thread) CloseHandle(thread);
    if (next == INVALID_HANDLE_VALUE) {
      Log("other processes of the app cannot ask any more: error %lu", GetLastError());
      return 0;
    }
    pipe = next;
  }
}

DWORD WINAPI Tell(void*) {
  for (;;) {
    const uint32_t seen = FileChanges();
    std::deque<Dropped> dropped;
    std::vector<std::pair<uint64_t, std::shared_ptr<Export>>> all;
    {
      Lock lock(&g_lock);
      dropped.swap(g_dropped);
      all.assign(g_exports.begin(), g_exports.end());
    }
    for (const Dropped& d : dropped) {
      Packet question, answer;
      question.Put(kDrop);
      question.Put(d.id);
      AskProcess(d.host, question, &answer);
    }
    for (auto& [id, e] : all) {
      Packet question;
      question.Put(kNews);
      question.Put(id);
      {
        Lock lock(&e->lock);
        const int mask = e->file->Poll(kAnything);
        const uint64_t moves = e->file->Moves();
        if (!e->uneven && mask == e->mask && moves == e->moves) continue;
        e->mask = mask;
        e->moves = moves;
        e->uneven = false;
        PutNews(e.get(), &question);
      }
      std::vector<DWORD> holders;
      {
        Lock lock(&g_lock);
        for (const auto& [host, count] : e->holders) holders.push_back(host);
      }
      for (DWORD host : holders) {
        Packet answer;
        AskProcess(host, question, &answer);
      }
    }
    all.clear();
    WaitForFileChange(seen, UINT64_MAX);
  }
}

}  // namespace

bool Served() { return t_serves; }

SECURITY_ATTRIBUTES* RightsOfFamily(PSID box) {
  // The person, Windows, and in a box the box: none of the person's other programs in boxes.
  std::wstring text = L"D:P(A;;GA;;;OW)(A;;GA;;;SY)";
  const auto add = [&text](PSID who) {
    LPWSTR sid = nullptr;
    if (!ConvertSidToStringSidW(who, &sid)) return;
    text += L"(A;;GA;;;" + std::wstring(sid) + L")";
    LocalFree(sid);
  };
  HANDLE token = nullptr;
  alignas(8) char data[256];
  DWORD size;
  OpenProcessToken(GetCurrentProcess(), TOKEN_QUERY, &token);
  if (token && GetTokenInformation(token, TokenUser, data, sizeof data, &size)) add(reinterpret_cast<TOKEN_USER*>(data)->User.Sid);
  if (token) CloseHandle(token);
  if (box) add(box);
  PSECURITY_DESCRIPTOR made = nullptr;
  if (!ConvertStringSecurityDescriptorToSecurityDescriptorW(text.c_str(), SDDL_REVISION_1, &made, nullptr)) {
    Log("no rights for the processes of an app: error %lu", GetLastError());
    return nullptr;
  }
  return new SECURITY_ATTRIBUTES{sizeof(SECURITY_ATTRIBUTES), made, FALSE};
}

SECURITY_ATTRIBUTES* FamilyRights() {
  static SECURITY_ATTRIBUTES* const rights = [] {
    HANDLE token = nullptr;
    alignas(8) char data[256];
    DWORD size;
    PSID box = nullptr;
    OpenProcessToken(GetCurrentProcess(), TOKEN_QUERY, &token);
    if (token && GetTokenInformation(token, TokenAppContainerSid, data, sizeof data, &size)) {
      box = reinterpret_cast<TOKEN_APPCONTAINER_INFORMATION*>(data)->TokenAppContainer;
    }
    if (token) CloseHandle(token);
    return RightsOfFamily(box);
  }();
  return rights;
}

bool WireServes() {
  static const bool good = [] {
    const HANDLE first = NewPipe(FILE_FLAG_FIRST_PIPE_INSTANCE);
    if (first == INVALID_HANDLE_VALUE) {
      Log("other processes of the app cannot ask this one: error %lu", GetLastError());
      return false;
    }
    CloseHandle(CreateThread(nullptr, 256 << 10, Listen, first, STACK_SIZE_PARAM_IS_A_RESERVATION, nullptr));
    CloseHandle(CreateThread(nullptr, 256 << 10, Tell, nullptr, STACK_SIZE_PARAM_IS_A_RESERVATION, nullptr));
    return true;
  }();
  return good;
}

bool AskProcess(DWORD host, const Packet& question, Packet* answer) {
  if (!WireServes()) return false;
  const std::shared_ptr<Peer> peer = PeerOf(host);
  if (peer == nullptr) return false;
  HANDLE pipe = INVALID_HANDLE_VALUE;
  {
    Lock lock(&peer->lock);
    if (peer->process == nullptr) return false;
    if (!peer->idle.empty()) {
      pipe = peer->idle.back();
      peer->idle.pop_back();
    }
  }
  if (pipe == INVALID_HANDLE_VALUE) {
    for (int tries = 0; tries < 200; tries++) {
      pipe = CreateFileW(PipeName(host).c_str(), GENERIC_READ | GENERIC_WRITE, 0, nullptr, OPEN_EXISTING, 0, nullptr);
      if (pipe != INVALID_HANDLE_VALUE || GetLastError() != ERROR_PIPE_BUSY) break;
      WaitNamedPipeW(PipeName(host).c_str(), 50);
    }
    const DWORD me = GetCurrentProcessId();
    if (pipe == INVALID_HANDLE_VALUE) {
      if (g_verbose) Log("process %lu of this app does not listen: error %lu", host, GetLastError());
      return false;
    }
    if (!WriteAll(pipe, &me, sizeof me)) {
      CloseHandle(pipe);
      return false;
    }
  }
  const char got = 1;
  if (!SendPacket(pipe, peer.get(), question) || !ReceivePacket(pipe, answer) ||
      (!answer->files.empty() && !WriteAll(pipe, &got, 1))) {
    CloseHandle(pipe);
    return false;
  }
  Lock lock(&peer->lock);
  if (peer->process == nullptr) {
    CloseHandle(pipe);
  } else {
    peer->idle.push_back(pipe);
  }
  return true;
}

std::string GiveFiles(DWORD host, const std::vector<std::pair<int, FileRef>>& files) {
  std::string all;
  const std::shared_ptr<Peer> peer = files.empty() ? nullptr : PeerOf(host);
  if (peer == nullptr) return all;
  for (const auto& [fd, file] : files) {
    Stat s;
    Wired w = {};
    if (file->GetStat(&s) == 0 && (s.mode & 0170000) == 0040000) {
      w.kind = 3;  // a folder: it is opened again
      w.flags = file->flags;
      w.path = static_cast<uint32_t>(file->path.size());
    } else {
      w = Pack(file, peer.get());
    }
    if (w.kind == 0) continue;
    all.append(reinterpret_cast<const char*>(&fd), sizeof fd);
    all.append(reinterpret_cast<const char*>(&w), sizeof w);
    all += file->path;
  }
  return all;
}

void TakeFiles(const std::string& all) {
  WireServes();
  for (size_t at = 0; at + sizeof(int) + sizeof(Wired) <= all.size();) {
    int fd;
    Wired w;
    memcpy(&fd, all.data() + at, sizeof fd);
    memcpy(&w, all.data() + at + sizeof fd, sizeof w);
    at += sizeof fd + sizeof w;
    const std::string path = all.substr(at, w.path);
    at += w.path;
    FileRef file;
    if (w.kind == 3) {
      if (OpenPath(-100, path, w.flags, 0, &file) != 0) file = nullptr;
    } else {
      file = Unpack(w, path);
    }
    if (file == nullptr) {
      Log("the open file %d, %s, did not come over", fd, path.c_str());
      continue;
    }
    // (What happened to it before this process listened, nobody could tell it.  Each answer has the news.)
    Stat s;
    if (w.kind == 2) file->GetStat(&s);
    const int here = AddFile(file, false);
    if (here == fd) continue;
    DupFile(here, fd, false);
    CloseFile(here);
  }
}

FileRef AskForBinder(DWORD host, int pid) {
  Packet question, answer;
  question.Put(kBinder);
  question.Put<uint64_t>(0);
  question.Put(pid);
  return AskProcess(host, question, &answer) ? answer.GetFile() : nullptr;
}

// ---------------------------------------------------------------- one file of another process
RemoteLink::RemoteLink(RemoteLink&& other) noexcept : state_(std::move(other.state_)) {}
RemoteLink& RemoteLink::operator=(RemoteLink&& other) noexcept {
  state_.swap(other.state_);
  return *this;
}

RemoteLink::~RemoteLink() {
  if (state_ == nullptr) return;
  {
    Lock lock(&g_lock);
    if (state_->gone) return;
    if (--state_->links == 0) g_remotes.erase({state_->host, state_->id});
    g_dropped.push_back({state_->host, state_->id});
  }
  FileChanged();  // (the thread that tells news waits for this)
}

int RemoteLink::Mask() const {
  Lock lock(&g_lock);
  return state_->gone ? 1 | 8 | 0x10 : state_->mask;
}
uint64_t RemoteLink::Moves() const {
  Lock lock(&g_lock);
  return state_->moves;
}
bool RemoteLink::Gone() const {
  Lock lock(&g_lock);
  return state_->gone;
}

int64_t RemoteLink::Ask(const Packet& question, Packet* answer) {
  if (!AskProcess(state_->host, question, answer)) {
    // Its end is noticed a moment later than its silence.
    Lock lock(&g_lock);
    state_->gone = true;
    return -kEPIPE;
  }
  const int64_t result = answer->Get<int64_t>();
  bool news = false;
  if (answer->at < answer->bytes.size()) {
    Lock lock(&g_lock);
    news = TakeNews(state_.get(), answer);
  }
  if (news) FileChanged();  // (others wait for them too, and hear them only once)
  return result;
}

int64_t RemoteLink::AskItsSort(Packet& question, Packet* answer) {
  Packet all;
  all.Put(static_cast<uint32_t>(kOfItsSort));
  all.Put(state_->id);
  all.bytes += question.bytes;
  all.files = std::move(question.files);
  return Ask(all, answer);
}
