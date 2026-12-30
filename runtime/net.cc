// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// Sockets.  The network ones are ordinary sockets of Windows, so everything that
// Windows does for its programs - the firewall, a filter, a VPN, the names in
// its hosts file - happens to Android's apps too.  There is no other way out.
//
// Unix sockets stay inside the process, whose parts find each other by the names
// that they bind.  Two names reach something else: that of Android's log, and the
// one where Android's C library asks for the addresses of names, which Windows finds.

#include "engine.h"
// (after windows.h, in its lean form)
#include <winsock2.h>
#include <ws2tcpip.h>
#include <mstcpip.h>
#include <iphlpapi.h>
#include <icmpapi.h>

#include <stdio.h>
#include <string.h>

#include <algorithm>
#include <deque>
#include <sstream>

#ifndef SIO_UDP_CONNRESET
#define SIO_UDP_CONNRESET _WSAIOW(IOC_VENDOR, 12)
#endif

namespace {

constexpr int kNonBlock = 04000;
enum {  // Linux
  kUnix = 1, kInet = 2, kInet6 = 10,
  kStream = 1, kDatagram = 2, kSeqPacket = 5,
  kPollIn = 1, kPollOut = 4, kPollErr = 8, kPollHup = 0x10, kPollReadHup = 0x2000,
  kMsgPeek = 2, kMsgTrunc = 0x20, kMsgDontWait = 0x40, kMsgWaitAll = 0x100,
  kEPROTONOSUPPORT = 93, kESOCKTNOSUPPORT = 94, kENOPROTOOPT = 92, kEISCONN = 106,
  kENOTCONN = 107, kEALREADY = 114, kEINPROGRESS = 115,
  kECONNRESET = 104, kEDESTADDRREQ = 89, kEMSGSIZE = 90, kEPROTOTYPE = 91, kEADDRINUSE = 98,
};

int Error(int windows) {
  switch (windows) {
    case WSAEWOULDBLOCK: return kEAGAIN;
    case WSAEINTR: return kEINTR;
    case WSAEACCES: return kEACCES;
    case WSAEFAULT: return kEFAULT;
    case WSAEINVAL: return kEINVAL;
    case WSAEMFILE: return kEMFILE;
    case WSAEINPROGRESS: return kEINPROGRESS;
    case WSAEALREADY: return kEALREADY;
    case WSAEDESTADDRREQ: return kEDESTADDRREQ;
    case WSAEMSGSIZE: return kEMSGSIZE;
    case WSAENOPROTOOPT: return kENOPROTOOPT;
    case WSAEPROTONOSUPPORT: return kEPROTONOSUPPORT;
    case WSAEOPNOTSUPP: return kEOPNOTSUPP;
    case WSAEAFNOSUPPORT: return kEAFNOSUPPORT;
    case WSAEADDRINUSE: return 98;
    case WSAEADDRNOTAVAIL: return 99;
    case WSAENETDOWN: return 100;
    case WSAENETUNREACH: return 101;
    case WSAENETRESET: return 102;
    case WSAECONNABORTED: return 103;
    case WSAECONNRESET: return kECONNRESET;
    case WSAENOBUFS: return 105;
    case WSAEISCONN: return kEISCONN;
    case WSAENOTCONN: return kENOTCONN;
    case WSAESHUTDOWN: return kEPIPE;
    case WSAETIMEDOUT: return kETIMEDOUT;
    case WSAECONNREFUSED: return kECONNREFUSED;
    case WSAEHOSTDOWN: return 112;
    case WSAEHOSTUNREACH: return 113;
    default: return kEIO;
  }
}
int64_t Failed() { return -Error(WSAGetLastError()); }

// Tries until there is an answer, or until the deadline or a signal.
template <typename F>
int64_t Wait(bool wait, uint64_t deadline, F attempt) {
  Thread* t = CurrentThread();
  for (;;) {
    const uint32_t seen = FileChanges();
    const int64_t result = attempt();
    if (result != -kEAGAIN || !wait || Nanoseconds(1) >= deadline) return result;
    if (t->pending & ~t->signal_mask) return -kEINTR;
    WaitForFileChange(seen, deadline);
  }
}

using Files = std::vector<FileRef>;
int64_t AskNetwork(uint64_t request, uint64_t argument);

// Addresses are in the form of Linux, as bytes.
class SocketFile : public File {
 public:
  SocketFile(int family, int type, int protocol)
      : family_(family), type_(type), protocol_(protocol) {}
  int64_t Read(void* data, uint64_t size, int64_t) override {
    return Receive(data, size, 0, nullptr, nullptr, nullptr);
  }
  int64_t Write(const void* data, uint64_t size, int64_t) override {
    return Send(data, size, 0, "", {});
  }
  int64_t GetStat(Stat* out) override { return StatSpecial(0140777, out); }
  int Sort() override { return kSocket; }
  int64_t Ioctl(uint64_t request, uint64_t argument) override {
    return request >= 0x8910 && request <= 0x8933 ? AskNetwork(request, argument) : -kENOTTY;
  }

  virtual int64_t ConnectTo(const std::string&) { return -kEOPNOTSUPP; }
  virtual int64_t Bind(const std::string&) { return -kEOPNOTSUPP; }
  virtual int64_t Listen(int) { return -kEOPNOTSUPP; }
  virtual int64_t Accept(FileRef*, std::string*) { return -kEOPNOTSUPP; }
  virtual int64_t Send(const void* data, uint64_t size, int flags, const std::string& to,
                       const Files& files) = 0;
  virtual int64_t Receive(void* data, uint64_t size, int flags, std::string* from, Files* files,
                          bool* cut) = 0;
  virtual int64_t Shutdown(int how) = 0;
  virtual int64_t Name(bool other, std::string* out) = 0;
  virtual int64_t SetOption(int, int, const std::string&) { return 0; }
  virtual int64_t GetOption(int, int, std::string*) { return -kENOPROTOOPT; }

  virtual int64_t AnyGetOption(int level, int name, std::string* out) {
    if (level == 1) {
      switch (name) {
        case 3: return Put(out, type_);
        case 30: return Put(out, listening_);
        case 38: return Put(out, protocol_);
        case 39: return Put(out, family_);
        case 20: return PutTime(out, receive_wait_);
        case 21: return PutTime(out, send_wait_);
      }
    }
    return GetOption(level, name, out);
  }
  int64_t AnySetOption(int level, int name, const std::string& value) {
    if (level == 1 && (name == 20 || name == 21)) {
      int64_t time[2];
      if (value.size() < sizeof time) return -kEINVAL;
      memcpy(time, value.data(), sizeof time);
      (name == 20 ? receive_wait_ : send_wait_) = time[0] * 1000000000ull + time[1] * 1000;
      return 0;
    }
    return SetOption(level, name, value);
  }

 protected:
  static int64_t Put(std::string* out, int value) {
    out->assign(reinterpret_cast<char*>(&value), sizeof value);
    return 0;
  }
  static int64_t PutTime(std::string* out, uint64_t ns) {
    const int64_t time[2] = {static_cast<int64_t>(ns / 1000000000),
                             static_cast<int64_t>(ns % 1000000000 / 1000)};
    out->assign(reinterpret_cast<const char*>(time), sizeof time);
    return 0;
  }
  bool MayWait(int message_flags) const {
    return ::MayWait(*this) && !(message_flags & kMsgDontWait);
  }
  static uint64_t Deadline(uint64_t wait) { return wait ? Nanoseconds(1) + wait : UINT64_MAX; }

  const int family_, type_, protocol_;
  bool listening_ = false;
  uint64_t receive_wait_ = 0, send_wait_ = 0;  // nanoseconds; 0: for ever
};

// ---- the network

class InetSocket;
SRWLOCK g_lock = SRWLOCK_INIT;
struct Entry {
  UINT message;  // a number that Windows uses again gets another message
  std::weak_ptr<InetSocket> socket;
};
std::map<SOCKET, Entry> g_sockets;
HWND g_window;  // where Windows tells that something happened at a socket

void OnSocketMessage(UINT message, SOCKET socket, int event, int error);

LRESULT CALLBACK WindowProc(HWND window, UINT message, WPARAM w, LPARAM l) {
  if (message >= WM_APP && message < 0xC000) {
    OnSocketMessage(message, w, WSAGETSELECTEVENT(l), WSAGETSELECTERROR(l));
    return 0;
  }
  return DefWindowProcW(window, message, w, l);
}

DWORD WINAPI Watch(void* ready) {
  WNDCLASSW c = {};
  c.lpfnWndProc = WindowProc;
  c.hInstance = GetModuleHandleW(nullptr);
  c.lpszClassName = L"android-run sockets";
  RegisterClassW(&c);
  g_window = CreateWindowW(c.lpszClassName, L"", 0, 0, 0, 0, 0, HWND_MESSAGE, nullptr, c.hInstance,
                           nullptr);
  if (g_window == nullptr) Die("no window for sockets: %lu", GetLastError());
  SetEvent(ready);
  MSG m;
  while (GetMessageW(&m, nullptr, 0, 0) > 0) DispatchMessageW(&m);
  return 0;
}

void Start() {
  static INIT_ONCE once = INIT_ONCE_STATIC_INIT;
  InitOnceExecuteOnce(&once, [](PINIT_ONCE, void*, void**) -> BOOL {
    WSADATA data;
    if (int e = WSAStartup(MAKEWORD(2, 2), &data)) Die("no network in Windows: %d", e);
    HANDLE ready = CreateEventW(nullptr, TRUE, FALSE, nullptr);
    CloseHandle(CreateThread(nullptr, 0, Watch, ready, 0, nullptr));
    WaitForSingleObject(ready, INFINITE);
    CloseHandle(ready);
    return TRUE;
  }, nullptr, nullptr);
}

// The address in the form of Windows, where only the number of IPv6 differs.
int64_t ToWindows(const std::string& address, int family, sockaddr_storage* out, int* size) {
  uint16_t kind = 0;
  if (address.size() < 2) return -kEINVAL;
  memcpy(&kind, address.data(), 2);
  if (kind != family) return -kEAFNOSUPPORT;
  *size = kind == kInet6 ? sizeof(sockaddr_in6) : sizeof(sockaddr_in);
  if (address.size() < static_cast<size_t>(kind == kInet6 ? 24 : *size)) return -kEINVAL;
  memset(out, 0, sizeof *out);
  memcpy(out, address.data(), std::min<size_t>(address.size(), *size));
  out->ss_family = kind == kInet6 ? AF_INET6 : AF_INET;
  return 0;
}
std::string FromWindows(const sockaddr_storage& address) {
  const bool six = address.ss_family == AF_INET6;
  std::string out(reinterpret_cast<const char*>(&address),
                  six ? sizeof(sockaddr_in6) : sizeof(sockaddr_in));
  const uint16_t kind = six ? kInet6 : kInet;
  memcpy(out.data(), &kind, 2);
  return out;
}

class InetSocket : public SocketFile {
 public:
  using SocketFile::SocketFile;
  ~InetSocket() override {
    if (s_ == INVALID_SOCKET) return;
    {
      Lock lock(&g_lock);
      g_sockets.erase(s_);
    }
    if (closesocket(s_) && WSAGetLastError() == WSAEWOULDBLOCK) {
      // It would have to wait for the last data; Windows can do that by itself.
      const linger none = {0, 0};
      setsockopt(s_, SOL_SOCKET, SO_LINGER, reinterpret_cast<const char*>(&none), sizeof none);
      closesocket(s_);
    }
  }

  static int64_t Make(int family, int type, int protocol, SOCKET s, FileRef* out) {
    Start();
    const bool given = s != INVALID_SOCKET;
    if (!given) {
      s = WSASocketW(family == kInet6 ? AF_INET6 : AF_INET, type == kStream ? SOCK_STREAM : SOCK_DGRAM,
                     type == kStream ? IPPROTO_TCP : IPPROTO_UDP, nullptr, 0,
                     WSA_FLAG_OVERLAPPED | WSA_FLAG_NO_HANDLE_INHERIT);
      if (s == INVALID_SOCKET) return Failed();
      if (family == kInet6) {  // as Linux: it reaches IPv4 too
        DWORD no = 0;
        setsockopt(s, IPPROTO_IPV6, IPV6_V6ONLY, reinterpret_cast<char*>(&no), sizeof no);
      }
      if (type == kDatagram) {  // an answer "nobody is there" is not the end of the socket
        BOOL no = FALSE;
        DWORD n;
        WSAIoctl(s, SIO_UDP_CONNRESET, &no, sizeof no, nullptr, 0, &n, nullptr, nullptr);
      }
    }
    auto f = std::make_shared<InetSocket>(family, type, type == kStream ? 6 : 17);
    f->s_ = s;
    f->state_ = given ? kConnected : kNew;
    f->bound_ = given;
    char name[40];
    snprintf(name, sizeof name, "socket:[%llu]", static_cast<unsigned long long>(s));
    f->path = name;
    UINT message;
    {
      static UINT next;
      Lock lock(&g_lock);
      message = WM_APP + next++ % 0x3000;
      g_sockets[s] = {message, f};
    }
    if (WSAAsyncSelect(s, g_window, message, FD_READ | FD_WRITE | FD_ACCEPT | FD_CONNECT | FD_CLOSE)) {
      return Failed();
    }
    (void)protocol;
    *out = f;
    return 0;
  }

  void OnEvent(int event, int error) {
    Lock lock(&lock_);
    if (event == FD_CONNECT) {
      state_ = error ? kFailed : kConnected;
      error_ = error ? Error(error) : 0;
    } else if (event == FD_CLOSE) {
      closed_ = true;
      if (error) error_ = Error(error);
    } else if (event == FD_WRITE) {
      full_ = false;
    }
  }

  int64_t ConnectTo(const std::string& address) override {
    sockaddr_storage to;
    int size;
    uint16_t kind = 0;
    memcpy(&kind, address.data(), std::min<size_t>(address.size(), 2));
    if (kind == 0 && type_ == kDatagram) {  // takes the connection back
      memset(&to, 0, sizeof to);
      to.ss_family = family_ == kInet6 ? AF_INET6 : AF_INET;
      connect(s_, reinterpret_cast<sockaddr*>(&to),
              family_ == kInet6 ? sizeof(sockaddr_in6) : sizeof(sockaddr_in));
      connected_ = false;
      return 0;
    }
    if (int64_t e = ToWindows(address, family_, &to, &size)) return e;
    const bool local = Loopback(&to);
    if (type_ == kDatagram) {
      if (connect(s_, reinterpret_cast<sockaddr*>(&to), size)) return Failed();
      connected_ = bound_ = true;
      return 0;
    }
    if (local && Boxed() && state_ == kNew && ProxyIsHere(PortOf(to))) return ConnectOutside(to);
    {
      Lock lock(&lock_);
      if (state_ == kConnected) return -kEISCONN;
      if (state_ == kConnecting) return -kEALREADY;
      if (state_ == kListening) return -kEINVAL;
      if (local) {  // "refused" is final there; Windows would ask three times
        TCP_INITIAL_RTO_PARAMETERS once = {TCP_INITIAL_RTO_UNSPECIFIED_RTT,
                                           static_cast<UCHAR>(-2)};
        DWORD n;
        WSAIoctl(s_, SIO_TCP_INITIAL_RTO, &once, sizeof once, nullptr, 0, &n, nullptr, nullptr);
      }
      state_ = kConnecting;
      error_ = 0;
      bound_ = true;
      if (connect(s_, reinterpret_cast<sockaddr*>(&to), size)) {
        const int e = WSAGetLastError();
        if (e != WSAEWOULDBLOCK) {
          state_ = kNew;
          return -Error(e);
        }
      }
    }
    if (!MayWait(0)) return -kEINPROGRESS;
    const int64_t e = Wait(true, Deadline(send_wait_), [&]() -> int64_t {
      Lock lock(&lock_);
      if (state_ == kConnecting) return -kEAGAIN;
      const int error = std::exchange(error_, 0);
      return state_ == kConnected ? 0 : -(error ? error : kECONNREFUSED);
    });
    return e == -kEAGAIN ? -kEINPROGRESS : e;
  }

  int64_t Bind(const std::string& address) override {
    sockaddr_storage to;
    int size;
    if (int64_t e = ToWindows(address, family_, &to, &size)) return e;
    if (bind(s_, reinterpret_cast<sockaddr*>(&to), size)) return Failed();
    bound_ = true;
    return 0;
  }

  int64_t Listen(int most) override {
    if (type_ != kStream) return -kEOPNOTSUPP;
    if (!BindAnywhere()) return Failed();
    if (listen(s_, std::clamp(most, 1, 1024))) return Failed();
    Lock lock(&lock_);
    state_ = kListening;
    listening_ = true;
    return 0;
  }

  int64_t Accept(FileRef* out, std::string* from) override {
    if (state_ != kListening) return -kEINVAL;
    SOCKET s = INVALID_SOCKET;
    sockaddr_storage address = {};
    const int64_t e = Wait(MayWait(0), Deadline(receive_wait_), [&]() -> int64_t {
      if (shut_ & 1) return -kEINVAL;
      int size = sizeof address;
      s = accept(s_, reinterpret_cast<sockaddr*>(&address), &size);
      return s == INVALID_SOCKET ? Failed() : 0;
    });
    if (e != 0) return e;
    *from = FromWindows(address);
    return Make(family_, type_, protocol_, s, out);
  }

  int64_t Send(const void* data, uint64_t size, int flags, const std::string& to,
               const Files&) override {
    const char* p = static_cast<const char*>(data);
    if (type_ == kDatagram) {
      sockaddr_storage address;
      int address_size = 0;
      if (!to.empty()) {
        if (int64_t e = ToWindows(to, family_, &address, &address_size)) return e;
        Loopback(&address);
      } else if (!connected_) {
        return -kEDESTADDRREQ;
      }
      if (size > 65507) return -kEMSGSIZE;
      return Wait(MayWait(flags), Deadline(send_wait_), [&]() -> int64_t {
        Lock lock(&lock_);
        const int n = sendto(s_, p, static_cast<int>(size), 0,
                             address_size ? reinterpret_cast<sockaddr*>(&address) : nullptr,
                             address_size);
        bound_ = true;
        if (n >= 0) return n;
        if (WSAGetLastError() == WSAEWOULDBLOCK) full_ = true;
        return Failed();
      });
    }
    uint64_t done = 0;
    do {
      const int64_t n = Wait(MayWait(flags), Deadline(send_wait_), [&]() -> int64_t {
        Lock lock(&lock_);
        if (state_ == kConnecting) return -kEAGAIN;
        if (state_ != kConnected || (shut_ & 2)) return -kEPIPE;
        const int n = send(s_, p + done, static_cast<int>(std::min<uint64_t>(size - done, 256 << 10)),
                           flags & 1);
        if (n >= 0) return n;
        const int e = WSAGetLastError();
        if (e == WSAEWOULDBLOCK) full_ = true;
        return e == WSAECONNABORTED ? -kEPIPE : -Error(e);
      });
      if (n < 0) return done ? static_cast<int64_t>(done) : n;
      done += n;
    } while (done < size);
    return done;
  }

  int64_t Receive(void* data, uint64_t size, int flags, std::string* from, Files*,
                  bool* cut) override {
    char* p = static_cast<char*>(data);
    size = std::min<uint64_t>(size, 1 << 30);
    if (type_ == kDatagram && !BindAnywhere()) return Failed();
    if (type_ == kStream && size == 0) return 0;
    uint64_t done = 0;
    do {
      const int64_t n = Wait(MayWait(flags), Deadline(receive_wait_), [&]() -> int64_t {
        Lock lock(&lock_);
        if (type_ == kStream) {
          if (state_ == kConnecting) return -kEAGAIN;
          if (state_ != kConnected) return -(error_ ? std::exchange(error_, 0) : kENOTCONN);
        }
        sockaddr_storage address = {};
        int address_size = sizeof address;
        const bool names = type_ == kDatagram && from != nullptr;
        const int n = recvfrom(s_, p + done, static_cast<int>(size - done), flags & 3,
                               names ? reinterpret_cast<sockaddr*>(&address) : nullptr,
                               names ? &address_size : nullptr);
        const int e = n < 0 ? WSAGetLastError() : 0;
        if (names && (n >= 0 || e == WSAEMSGSIZE)) *from = FromWindows(address);
        if (n >= 0) return n;
        if (e == WSAEMSGSIZE) {
          if (cut) *cut = true;
          return size;
        }
        if (e == WSAESHUTDOWN || (e == WSAEWOULDBLOCK && (shut_ & 1))) return 0;
        if (e == WSAECONNABORTED || e == WSAECONNRESET) error_ = 0;
        return e == WSAECONNABORTED ? -kECONNRESET : -Error(e);
      });
      if (n < 0) return done ? static_cast<int64_t>(done) : n;
      done += n;
      if (n == 0) break;
    } while (type_ == kStream && (flags & kMsgWaitAll) && !(flags & kMsgPeek) && done < size);
    return done;
  }

  int64_t Shutdown(int how) override {
    if (type_ == kStream && state_ != kConnected && state_ != kListening) return -kENOTCONN;
    if (type_ == kDatagram && !connected_) return -kENOTCONN;
    if (state_ != kListening) shutdown(s_, how);
    {
      Lock lock(&lock_);
      shut_ |= how + 1;
    }
    FileChanged();
    return 0;
  }

  int64_t Name(bool other, std::string* out) override {
    sockaddr_storage address = {};
    address.ss_family = family_ == kInet6 ? AF_INET6 : AF_INET;
    int size = sizeof address;
    if (other) {
      if (type_ == kStream && state_ != kConnected) return -kENOTCONN;
      if (getpeername(s_, reinterpret_cast<sockaddr*>(&address), &size)) return Failed();
    } else if (bound_ && getsockname(s_, reinterpret_cast<sockaddr*>(&address), &size)) {
      return Failed();
    }
    *out = FromWindows(address);
    return 0;
  }

  int Poll(int events) override {
    WSAPOLLFD p = {s_, POLLRDNORM, 0};
    int ready = 0;
    Lock lock(&lock_);
    if (type_ == kStream && state_ != kConnected) {
      if (state_ == kConnecting) return 0;
      if (state_ == kNew) ready = kPollOut | kPollHup;
      if (state_ == kFailed) ready = kPollIn | kPollOut | kPollErr | kPollHup | kPollReadHup;
      if (state_ == kListening && WSAPoll(&p, 1, 0) > 0) ready = kPollIn;
      return ready & (events | kPollErr | kPollHup);
    }
    if (!full_) ready |= kPollOut;
    if (closed_ || (shut_ & 1)) ready |= kPollIn | kPollReadHup;
    if (closed_ && error_) ready |= kPollErr | kPollHup;
    if (closed_ && (shut_ & 2)) ready |= kPollHup;
    if ((events & kPollIn) && !(ready & kPollIn) && (type_ == kStream || bound_) &&
        WSAPoll(&p, 1, 0) > 0) {
      ready |= kPollIn;
    }
    return ready & (events | kPollErr | kPollHup);
  }

  int64_t Ioctl(uint64_t request, uint64_t argument) override {
    if (request == 0x541B) {  // FIONREAD
      u_long n = 0;
      if (ioctlsocket(s_, FIONREAD, &n)) return Failed();
      return WriteGuest(argument, static_cast<int>(n)) ? 0 : -kEFAULT;
    }
    if (request == 0x5421) {  // FIONBIO
      int on;
      if (!ReadGuest(argument, &on)) return -kEFAULT;
      flags = on ? flags | kNonBlock : flags & ~kNonBlock;
      return 0;
    }
    return SocketFile::Ioctl(request, argument);
  }

  int64_t SetOption(int level, int name, const std::string& value) override {
    int level2, name2;
    std::string data = value;
    switch (Option(level, name, &level2, &name2)) {
      case kUnknown: return -kENOPROTOOPT;
      case kIgnored: return 0;
      case kLinger: {
        int v[2];
        if (value.size() < sizeof v) return -kEINVAL;
        memcpy(v, value.data(), sizeof v);
        const linger l = {static_cast<u_short>(v[0] != 0),
                          static_cast<u_short>(std::clamp(v[1], 0, 65535))};
        data.assign(reinterpret_cast<const char*>(&l), sizeof l);
        break;
      }
      case kGroup: {  // struct group_req: a number, then an address
        if (value.size() < 8 + 16) return -kEINVAL;
        sockaddr_storage address;
        int size;
        uint16_t kind;
        memcpy(&kind, value.data() + 8, 2);
        if (int64_t e = ToWindows(value.substr(8), kind, &address, &size)) return e;
        GROUP_REQ g = {};
        memcpy(&g.gr_interface, value.data(), 4);
        g.gr_group = address;
        data.assign(reinterpret_cast<const char*>(&g), sizeof g);
        break;
      }
      case kMember: {  // struct ip_mreqn: the interface as an address or a number
        if (value.size() < 8) return -kEINVAL;
        uint32_t number = 0;
        if (value.size() >= 12) memcpy(&number, value.data() + 8, 4);
        data.resize(8);
        if (number) {
          number = htonl(number);
          memcpy(data.data() + 4, &number, 4);
        }
        break;
      }
      case kPlain: {
        int v = 0;
        memcpy(&v, value.data(), std::min<size_t>(value.size(), 4));
        if (level == 0 && name == 32 && value.size() >= 12) memcpy(&v, value.data() + 8, 4);
        if (level == 0 && name == 32 && value.size() >= 12) v = htonl(v);
        data.assign(reinterpret_cast<const char*>(&v), 4);
        break;
      }
    }
    return setsockopt(s_, level2, name2, data.data(), static_cast<int>(data.size())) ? Failed() : 0;
  }

  int64_t GetOption(int level, int name, std::string* out) override {
    if (level == 1 && name == 4) {
      Lock lock(&lock_);
      return Put(out, std::exchange(error_, 0));
    }
    int level2, name2;
    const int kind = Option(level, name, &level2, &name2);
    if (kind == kUnknown || kind == kGroup || kind == kMember) return -kENOPROTOOPT;
    if (kind == kIgnored) return Put(out, 0);
    char data[16] = {};
    int size = kind == kLinger ? sizeof(linger) : 4;
    if (getsockopt(s_, level2, name2, data, &size)) return Failed();
    if (kind == kLinger) {
      linger l;
      memcpy(&l, data, sizeof l);
      const int v[2] = {l.l_onoff, l.l_linger};
      out->assign(reinterpret_cast<const char*>(v), sizeof v);
      return 0;
    }
    int v = 0;
    memcpy(&v, data, std::min(size, 4));
    return Put(out, v);
  }

 private:
  enum State { kNew, kListening, kConnecting, kConnected, kFailed };
  enum { kUnknown, kIgnored, kPlain, kLinger, kGroup, kMember };

  int Option(int level, int name, int* level2, int* name2) const {
    const auto is = [&](int l, int n, int kind = kPlain) {
      *level2 = l;
      *name2 = n;
      return kind;
    };
    switch (level) {
      case 1:
        switch (name) {
          // For TCP, Windows gives a used address again without being asked,
          // and with this option it would take one from another program.
          case 2: case 15: return type_ == kDatagram ? is(SOL_SOCKET, SO_REUSEADDR) : kIgnored;
          case 6: return is(SOL_SOCKET, SO_BROADCAST);
          case 7: case 32: return is(SOL_SOCKET, SO_SNDBUF);
          case 8: case 33: return is(SOL_SOCKET, SO_RCVBUF);
          case 9: return type_ == kStream ? is(SOL_SOCKET, SO_KEEPALIVE) : kIgnored;
          case 10: return type_ == kStream ? is(SOL_SOCKET, SO_OOBINLINE) : kIgnored;
          case 13: return type_ == kStream ? is(SOL_SOCKET, SO_LINGER, kLinger) : kIgnored;
          case 5: case 12: case 16: case 18: case 29: case 36: case 46: return kIgnored;
        }
        return kUnknown;
      case 6:
        switch (name) {
          case 1: return is(IPPROTO_TCP, TCP_NODELAY);
          case 4: return is(IPPROTO_TCP, 3 /* TCP_KEEPIDLE */);
          case 5: return is(IPPROTO_TCP, 17 /* TCP_KEEPINTVL */);
          case 6: return is(IPPROTO_TCP, 16 /* TCP_KEEPCNT */);
          case 3: case 12: case 18: case 23: case 25: return kIgnored;
        }
        return kUnknown;
      case 0:
        switch (name) {
          case 1: case 8: case 10: case 11: case 12: case 13: case 24: case 49: return kIgnored;
          case 2: return is(IPPROTO_IP, IP_TTL);
          case 32: return is(IPPROTO_IP, IP_MULTICAST_IF);
          case 33: return is(IPPROTO_IP, IP_MULTICAST_TTL);
          case 34: return is(IPPROTO_IP, IP_MULTICAST_LOOP);
          case 35: return is(IPPROTO_IP, IP_ADD_MEMBERSHIP, kMember);
          case 36: return is(IPPROTO_IP, IP_DROP_MEMBERSHIP, kMember);
          case 42: return is(IPPROTO_IP, MCAST_JOIN_GROUP, kGroup);
          case 45: return is(IPPROTO_IP, MCAST_LEAVE_GROUP, kGroup);
        }
        return kUnknown;
      case 41:
        switch (name) {
          case 23: case 25: case 29: case 49: case 66: case 67: return kIgnored;
          case 16: return is(IPPROTO_IPV6, IPV6_UNICAST_HOPS);
          case 17: return is(IPPROTO_IPV6, IPV6_MULTICAST_IF);
          case 18: return is(IPPROTO_IPV6, IPV6_MULTICAST_HOPS);
          case 19: return is(IPPROTO_IPV6, IPV6_MULTICAST_LOOP);
          case 26: return is(IPPROTO_IPV6, IPV6_V6ONLY);
          case 42: return is(IPPROTO_IPV6, MCAST_JOIN_GROUP, kGroup);
          case 45: return is(IPPROTO_IPV6, MCAST_LEAVE_GROUP, kGroup);
        }
        return kUnknown;
    }
    return kUnknown;
  }

  bool BindAnywhere() {
    Lock lock(&lock_);
    if (bound_) return true;
    sockaddr_storage any = {};
    any.ss_family = family_ == kInet6 ? AF_INET6 : AF_INET;
    if (bind(s_, reinterpret_cast<sockaddr*>(&any),
             family_ == kInet6 ? sizeof(sockaddr_in6) : sizeof(sockaddr_in))) {
      return false;
    }
    return bound_ = true;
  }

  static int PortOf(const sockaddr_storage& a) {
    return ntohs(a.ss_family == AF_INET ? reinterpret_cast<const sockaddr_in*>(&a)->sin_port : reinterpret_cast<const sockaddr_in6*>(&a)->sin6_port);
  }

  // The proxy of Windows on this computer, where only the process outside gets (proxy.cc).  Its connection takes the place of this socket.
  int64_t ConnectOutside(const sockaddr_storage& to) {
    const bool four = to.ss_family == AF_INET, mapped = !four && IN6_IS_ADDR_V4MAPPED(&reinterpret_cast<const sockaddr_in6*>(&to)->sin6_addr);
    HANDLE handle = nullptr;
    {
      Waits waits;
      AskOutside({"proxied", std::to_string(PortOf(to)), four ? "4" : mapped ? "46" : "6"}, nullptr, &handle);
    }
    if (!handle) return -kECONNREFUSED;
    const SOCKET s = reinterpret_cast<SOCKET>(handle);
    for (const auto& [level, name] : {std::pair{IPPROTO_TCP, TCP_NODELAY}, {SOL_SOCKET, SO_KEEPALIVE}}) {
      int value = 0, size = sizeof value;
      if (getsockopt(s_, level, name, reinterpret_cast<char*>(&value), &size) == 0) setsockopt(s, level, name, reinterpret_cast<char*>(&value), size);
    }
    Lock lock(&lock_);
    const SOCKET old = std::exchange(s_, s);
    UINT message;
    {
      Lock all(&g_lock);
      auto entry = g_sockets.extract(old);
      message = entry.mapped().message;
      entry.key() = s;
      g_sockets.insert(std::move(entry));
    }
    closesocket(old);
    state_ = kConnected;
    bound_ = true;
    return WSAAsyncSelect(s, g_window, message, FD_READ | FD_WRITE | FD_CLOSE) ? Failed() : 0;
  }

  // Whether it is this computer.  On Linux "no address" means that too.
  static bool Loopback(sockaddr_storage* address) {
    if (address->ss_family == AF_INET) {
      auto* a = reinterpret_cast<sockaddr_in*>(address);
      if (a->sin_addr.s_addr == 0) a->sin_addr.s_addr = htonl(INADDR_LOOPBACK);
      return (ntohl(a->sin_addr.s_addr) >> 24) == 127;
    }
    auto* a = reinterpret_cast<sockaddr_in6*>(address);
    uint8_t* b = a->sin6_addr.s6_addr;
    if (IN6_IS_ADDR_UNSPECIFIED(&a->sin6_addr)) b[15] = 1;
    if (IN6_IS_ADDR_V4MAPPED(&a->sin6_addr)) {
      if (!(b[12] | b[13] | b[14] | b[15])) b[12] = 127, b[15] = 1;
      return b[12] == 127;
    }
    return IN6_IS_ADDR_LOOPBACK(&a->sin6_addr);
  }

  SRWLOCK lock_ = SRWLOCK_INIT;
  SOCKET s_ = INVALID_SOCKET;
  State state_ = kNew;
  int error_ = 0;           // what SO_ERROR tells once
  bool full_ = false;       // Windows refused data, and will tell when it takes more
  bool closed_ = false;     // by the other side
  bool connected_ = false;  // a datagram socket with one partner
  bool bound_ = false;
  int shut_ = 0;            // 1 reading, 2 writing
};

void OnSocketMessage(UINT message, SOCKET s, int event, int error) {
  std::shared_ptr<InetSocket> socket;
  {
    Lock lock(&g_lock);
    auto it = g_sockets.find(s);
    if (it != g_sockets.end() && it->second.message == message) socket = it->second.socket.lock();
  }
  if (socket == nullptr) return;
  socket->OnEvent(event, error);
  FileChanged();
}

// ---- names

void PutNumber(std::string* out, uint32_t value) {
  value = htonl(value);
  out->append(reinterpret_cast<const char*>(&value), 4);
}

std::wstring Wide(const std::string& s) {
  std::wstring w(MultiByteToWideChar(CP_UTF8, 0, s.data(), static_cast<int>(s.size()), nullptr, 0), 0);
  MultiByteToWideChar(CP_UTF8, 0, s.data(), static_cast<int>(s.size()), w.data(),
                      static_cast<int>(w.size()));
  return w;
}
std::string Narrow(const wchar_t* w) {
  std::string s(WideCharToMultiByte(CP_UTF8, 0, w, -1, nullptr, 0, nullptr, nullptr), 0);
  WideCharToMultiByte(CP_UTF8, 0, w, -1, s.data(), static_cast<int>(s.size()), nullptr, nullptr);
  while (!s.empty() && s.back() == 0) s.pop_back();
  return s;
}

const std::string kFound("222\0", 4), kNotFound("401\0\0\0\0\0", 8);

// The names that Android itself knows, from its own file: an address and its names in each line.  Its "localhost" is
// 127.0.0.1 and nothing else.  Windows says ::1 first, and for 127.0.0.1 it has the name of the computer.
struct KnownNames {
  int family = 0;
  std::string address;
  std::vector<std::string> names;
};
const std::vector<KnownNames>& OwnNames() {
  static const std::vector<KnownNames> all = [] {
    std::vector<KnownNames> out;
    FileRef file;
    std::string text(1 << 16, '\0');
    int64_t n = OpenPath(-100, "/system/etc/hosts", 0, 0, &file);
    if (n == 0) n = file->Read(text.data(), text.size(), 0);
    if (n < 0) Log("Android's own names cannot be read: %lld", static_cast<long long>(-n));
    text.resize(static_cast<size_t>(std::max<int64_t>(n, 0)));
    std::istringstream lines(text);
    for (std::string line; std::getline(lines, line);) {
      std::istringstream words(line.substr(0, line.find('#')));
      KnownNames one;
      in6_addr any;
      if (!(words >> one.address)) continue;
      if (inet_pton(AF_INET, one.address.c_str(), &any) == 1) one.family = kInet;
      if (inet_pton(AF_INET6, one.address.c_str(), &any) == 1) one.family = kInet6;
      for (std::string name; words >> name;) one.names.push_back(name);
      if (one.family != 0 && !one.names.empty()) out.push_back(one);
    }
    return out;
  }();
  return all;
}

// The lines with this name; family 0: of both.
std::vector<const KnownNames*> OwnNamesLike(const std::string& name, int family) {
  std::vector<const KnownNames*> out;
  for (const KnownNames& one : OwnNames()) {
    if (family != 0 && family != one.family) continue;
    for (const std::string& n : one.names) {
      if (_stricmp(n.c_str(), name.c_str()) != 0) continue;
      out.push_back(&one);
      break;
    }
  }
  return out;
}

// What Android's netd service does: "getaddrinfo name service flags family type
// protocol network", "gethostbyname network name family" and "gethostbyaddr
// address size family network", each with an answer in its own form.
std::string FindName(const std::string& request) {
  std::vector<std::string> w;
  for (size_t at = 0; at < request.size();) {
    const size_t end = std::min(request.find(' ', at), request.size());
    if (end > at) w.push_back(request.substr(at, end - at));
    at = end + 1;
  }
  Start();
  const auto windows_family = [](int f) { return f == kInet6 ? AF_INET6 : f == kInet ? AF_INET : AF_UNSPEC; };
  if (w.size() >= 7 && w[0] == "getaddrinfo") {
    ADDRINFOW hints = {}, *list = nullptr;
    const int flags = atoi(w[3].c_str()), type = atoi(w[5].c_str());
    hints.ai_flags = (flags < 0 ? 0 : flags & 0xF0F) | AI_ADDRCONFIG;
    hints.ai_family = windows_family(atoi(w[4].c_str()));
    hints.ai_socktype = type == kDatagram ? SOCK_DGRAM : SOCK_STREAM;
    const std::wstring name = Wide(w[1]), service = Wide(w[2]);
    const wchar_t* n = w[1] == "^" ? nullptr : name.c_str();
    const wchar_t* s = w[2] == "^" ? nullptr : service.c_str();
    std::string out = kFound;
    const auto put = [&](const std::string* known) {  // (known: its name in Android's file)
      for (ADDRINFOW* a = list; a != nullptr; a = a->ai_next) {
        if (a->ai_family != AF_INET && a->ai_family != AF_INET6) continue;
        sockaddr_storage address = {};
        memcpy(&address, a->ai_addr, std::min(a->ai_addrlen, sizeof address));
        const std::string bytes = FromWindows(address);
        for (int t = kStream; t <= kDatagram; t++) {
          if (type > 0 && t != type) continue;
          PutNumber(&out, 1);
          PutNumber(&out, std::max(flags, 0));
          PutNumber(&out, a->ai_family == AF_INET6 ? kInet6 : kInet);
          PutNumber(&out, t);
          PutNumber(&out, t == kStream ? 6 : 17);
          PutNumber(&out, static_cast<uint32_t>(bytes.size()));
          out += bytes;
          const std::string canonical = !a->ai_canonname ? "" : known ? *known : Narrow(a->ai_canonname);
          PutNumber(&out, canonical.empty() ? 0 : static_cast<uint32_t>(canonical.size() + 1));
          if (!canonical.empty()) out.append(canonical.c_str(), canonical.size() + 1);
        }
      }
      FreeAddrInfoW(list);
      list = nullptr;
    };
    if (n != nullptr) {
      bool found = false;
      for (const KnownNames* own : OwnNamesLike(w[1], atoi(w[4].c_str()))) {
        ADDRINFOW only = hints;
        only.ai_flags = (hints.ai_flags & ~AI_ADDRCONFIG) | AI_NUMERICHOST;
        if (GetAddrInfoW(Wide(own->address).c_str(), s, &only, &list) != 0) continue;
        put(&own->names[0]);
        found = true;
      }
      if (found) {
        PutNumber(&out, 0);
        return out;
      }
    }
    int e = GetAddrInfoW(n, s, &hints, &list);
    if (e != 0) {  // a computer whose only network is itself
      hints.ai_flags &= ~AI_ADDRCONFIG;
      e = GetAddrInfoW(n, s, &hints, &list);
    }
    if (e != 0) return kNotFound;
    put(nullptr);
    PutNumber(&out, 0);
    return out;
  }
  const auto host = [](const std::string& name, int family, const std::vector<std::string>& found) {
    std::string out = kFound;
    PutNumber(&out, static_cast<uint32_t>(name.size() + 1));
    out.append(name.c_str(), name.size() + 1);
    PutNumber(&out, 0);
    PutNumber(&out, family);
    PutNumber(&out, family == kInet6 ? 16 : 4);
    for (const std::string& a : found) {
      PutNumber(&out, 16);  // (netd sends 16 bytes for both)
      out += a;
      out.append(16 - a.size(), 0);
    }
    PutNumber(&out, 0);
    return out;
  };
  if (w.size() >= 4 && w[0] == "gethostbyname") {
    ADDRINFOW hints = {}, *list = nullptr;
    const int family = atoi(w[3].c_str()) == kInet6 ? kInet6 : kInet;
    hints.ai_family = windows_family(family);
    hints.ai_socktype = SOCK_STREAM;
    std::vector<std::string> found;
    const std::vector<const KnownNames*> own = OwnNamesLike(w[2], family);
    for (const KnownNames* one : own) {
      char bytes[16] = {};
      inet_pton(windows_family(family), one->address.c_str(), bytes);
      found.emplace_back(bytes, family == kInet6 ? 16 : 4);
    }
    if (!found.empty()) return host(own[0]->names[0], family, found);
    if (GetAddrInfoW(Wide(w[2]).c_str(), nullptr, &hints, &list)) return kNotFound;
    for (ADDRINFOW* a = list; a != nullptr && found.size() < 30; a = a->ai_next) {
      const char* p = reinterpret_cast<const char*>(a->ai_addr);
      found.emplace_back(family == kInet6 ? p + 8 : p + 4, family == kInet6 ? 16 : 4);
    }
    FreeAddrInfoW(list);
    return host(w[2], family, found);
  }
  if (w.size() >= 4 && w[0] == "gethostbyaddr") {
    const int family = atoi(w[3].c_str()) == kInet6 ? kInet6 : kInet;
    sockaddr_storage address = {};
    address.ss_family = windows_family(family);
    char* p = reinterpret_cast<char*>(&address) + (family == kInet6 ? 8 : 4);
    if (inet_pton(address.ss_family, w[1].c_str(), p) != 1) return kNotFound;
    for (const KnownNames& own : OwnNames()) {
      char bytes[16] = {};
      const size_t size = family == kInet6 ? 16 : 4;
      if (own.family != family || inet_pton(address.ss_family, own.address.c_str(), bytes) != 1 || memcmp(bytes, p, size) != 0) continue;
      return host(own.names[0], family, {std::string(p, size)});
    }
    wchar_t name[NI_MAXHOST];
    if (GetNameInfoW(reinterpret_cast<sockaddr*>(&address),
                     family == kInet6 ? sizeof(sockaddr_in6) : sizeof(sockaddr_in), name, NI_MAXHOST,
                     nullptr, 0, NI_NAMEREQD)) {
      return kNotFound;
    }
    return host(Narrow(name), family, {std::string(p, family == kInet6 ? 16 : 4)});
  }
  if (g_verbose) Log("a question about names that is not known: %s", request.c_str());
  return kNotFound;
}

// ---- inside the process

void WriteLog(const char* p, uint64_t size) {
  if (size < 14 || p[0] == 2) return;  // (2: events, which are not text)
  static const char kLetters[] = "??VDIWEFS";
  const std::string text(p + 12, size - 12);
  const size_t zero = text.find('\0');
  const std::string tag = text.substr(0, zero);
  std::string message = zero == std::string::npos ? "" : text.substr(zero + 1);
  while (!message.empty() && (message.back() == '\0' || message.back() == '\n')) message.pop_back();
  const uint8_t priority = p[11];
  const std::string line = std::string(1, priority < 9 ? kLetters[priority] : '?') + "/" + tag +
                           ": " + message + "\n";
  DWORD n;
  WriteFile(GetStdHandle(STD_ERROR_HANDLE), line.data(), static_cast<DWORD>(line.size()), &n, nullptr);
}

struct Pieces {  // what one side wrote and the other has not read
  struct Piece {
    std::string bytes;
    Files files;
    std::string from;
  };
  SRWLOCK lock = SRWLOCK_INIT;
  std::deque<Piece> pieces;
  size_t size = 0;
  bool ended = false;    // nothing more will be written
  bool ignored = false;  // nobody will read
};

class UnixSocket;
SRWLOCK g_names_lock = SRWLOCK_INIT;
std::map<std::string, std::weak_ptr<UnixSocket>> g_names;  // by path, or a zero and an abstract name

class UnixSocket : public SocketFile, public std::enable_shared_from_this<UnixSocket> {
 public:
  explicit UnixSocket(int type) : SocketFile(kUnix, type, 0) { path = "socket:[1]"; }
  ~UnixSocket() override { Shutdown(2); }

  static void Pair(int type, FileRef* a, FileRef* b) {
    auto x = std::make_shared<UnixSocket>(type), y = std::make_shared<UnixSocket>(type);
    x->in_ = y->out_ = std::make_shared<Pieces>();
    y->in_ = x->out_ = std::make_shared<Pieces>();
    *a = x;
    *b = y;
  }

  int64_t ConnectTo(const std::string& address) override {
    const std::string name(address.data() + 2, strnlen(address.data() + 2, address.size() - 2));
    if (name == "/dev/socket/logdw") {
      static const bool wanted = GetEnvironmentVariableW(L"ANDROID_RUN_LOG", nullptr, 0) != 0;
      log_ = wanted;
      return wanted ? 0 : -kENOENT;
    }
    if (name == "/dev/socket/dnsproxyd") {
      in_ = std::make_shared<Pieces>();
      names_ = true;
      return 0;
    }
    if (type_ != kDatagram && out_) return -kEISCONN;
    std::shared_ptr<UnixSocket> to;
    if (int64_t e = Find(address, &to)) {
      if (g_verbose) Log("nobody is at the socket %s", name.empty() ? address.c_str() + 3 : name.c_str());
      return e;
    }
    peer_ = address;
    if (type_ == kDatagram) {
      out_ = to->in_;
      many_ = true;
      return 0;
    }
    auto side = std::make_shared<UnixSocket>(type_);
    side->name_ = to->name_;
    side->peer_ = name_;
    side->in_ = std::make_shared<Pieces>();
    side->out_ = std::make_shared<Pieces>();
    {
      Lock lock(&to->lock_);
      if (!to->listening_ || to->closed_) return -kECONNREFUSED;
      in_ = side->out_;
      out_ = side->in_;
      to->come_.push_back(side);
    }
    FileChanged();
    return 0;
  }

  int64_t Bind(const std::string& address) override {
    if (!name_.empty()) return -kEINVAL;
    std::string whole = address, key;
    if (whole.size() == 2) {  // any name
      static LONG next = 0;
      char text[8];
      snprintf(text, sizeof text, "%05lx", static_cast<unsigned long>(InterlockedIncrement(&next)) & 0xFFFFF);
      whole += std::string(1, '\0') + text;
    }
    if (whole[2] == 0) {
      key = whole.substr(2);
    } else {  // a file shows the name to others
      FileRef file;
      const int64_t e = OpenPath(-100, whole.substr(2, strnlen(whole.data() + 2, whole.size() - 2)), 0302, 0666, &file);
      if (e != 0) return e == -kEEXIST ? -kEADDRINUSE : e;
      key = file->path;
    }
    Lock lock(&g_names_lock);
    for (auto it = g_names.begin(); it != g_names.end();) it = it->second.expired() ? g_names.erase(it) : std::next(it);
    if (key[0] == 0 && g_names.count(key)) return -kEADDRINUSE;  // (a file is new, whoever had its name before)
    g_names[key] = weak_from_this();
    name_ = whole;
    if (type_ == kDatagram && !in_) in_ = std::make_shared<Pieces>();
    return 0;
  }

  int64_t Listen(int) override {
    if (type_ == kDatagram) return -kEOPNOTSUPP;
    if (name_.empty() || out_) return -kEINVAL;
    Lock lock(&lock_);
    listening_ = true;
    return 0;
  }

  int64_t Accept(FileRef* out, std::string* from) override {
    if (!listening_) return type_ == kDatagram ? -kEOPNOTSUPP : -kEINVAL;
    std::shared_ptr<UnixSocket> side;
    const int64_t e = Wait(MayWait(0), Deadline(receive_wait_), [&]() -> int64_t {
      Lock lock(&lock_);
      if (closed_) return -kEINVAL;
      if (come_.empty()) return -kEAGAIN;
      side = come_.front();
      come_.pop_front();
      return 0;
    });
    if (e != 0) return e;
    *from = side->peer_.empty() ? std::string("\1\0", 2) : side->peer_;
    *out = side;
    return 0;
  }

  int64_t Ioctl(uint64_t request, uint64_t argument) override {
    if (request != 0x541B) return SocketFile::Ioctl(request, argument);
    int n = 0;  // FIONREAD
    if (in_) {
      Lock lock(&in_->lock);
      n = static_cast<int>(type_ == kStream ? in_->size : in_->pieces.empty() ? 0 : in_->pieces.front().bytes.size());
    }
    return WriteGuest(argument, n) ? 0 : -kEFAULT;
  }

  int64_t Send(const void* data, uint64_t size, int flags, const std::string& to,
               const Files& files) override {
    const char* p = static_cast<const char*>(data);
    if (log_) {
      WriteLog(p, size);
      return size;
    }
    if (names_) {
      request_.append(p, size);
      for (size_t end; (end = request_.find('\0')) != std::string::npos;) {
        std::string answer = FindName(request_.substr(0, end));
        request_.erase(0, end + 1);
        Lock lock(&in_->lock);
        in_->size += answer.size();
        in_->pieces.push_back({std::move(answer), {}});
      }
      FileChanged();
      return size;
    }
    std::shared_ptr<Pieces> there = out_;
    if (type_ == kDatagram && !to.empty()) {
      std::shared_ptr<UnixSocket> other;
      if (int64_t e = Find(to, &other)) return e;
      there = other->in_;
    }
    if (there == nullptr) return -kENOTCONN;
    const int64_t result = Wait(MayWait(flags), Deadline(send_wait_), [&]() -> int64_t {
      Lock lock(&there->lock);
      if (there->ignored || there->ended) return there == out_ && !many_ ? -kEPIPE : -kECONNREFUSED;
      if (there->size >= kMost) return -kEAGAIN;
      there->size += size;
      if (size || type_ != kStream) there->pieces.push_back({std::string(p, size), files, type_ == kStream ? "" : name_});
      return size;
    });
    FileChanged();
    return result;
  }

  int64_t Receive(void* data, uint64_t size, int flags, std::string* from, Files* files,
                  bool* cut) override {
    if (in_ == nullptr) return type_ == kStream ? -kEINVAL : -kENOTCONN;
    char* p = static_cast<char*>(data);
    const int64_t result = Wait(MayWait(flags), Deadline(receive_wait_), [&]() -> int64_t {
      Lock lock(&in_->lock);
      if (in_->pieces.empty()) return in_->ended ? 0 : -kEAGAIN;
      uint64_t done = 0;
      const bool peek = flags & kMsgPeek;
      for (auto it = in_->pieces.begin(); it != in_->pieces.end();) {
        const size_t n = std::min<uint64_t>(size - done, it->bytes.size());
        memcpy(p + done, it->bytes.data(), n);
        done += n;
        if (files) files->insert(files->end(), it->files.begin(), it->files.end());
        if (from) *from = it->from;
        if (type_ != kStream && n < it->bytes.size() && cut) *cut = true;
        const bool whole = type_ != kStream || n == it->bytes.size();
        const bool more = type_ == kStream && whole && done < size && it->files.empty();
        if (peek) {
          ++it;
        } else if (whole) {
          in_->size -= it->bytes.size();
          it = in_->pieces.erase(it);
        } else {
          in_->size -= n;
          it->bytes.erase(0, n);
          it->files.clear();
        }
        if (!more) break;
      }
      return done;
    });
    if (result > 0) FileChanged();
    return result;
  }

  int64_t Shutdown(int how) override {
    std::deque<std::shared_ptr<UnixSocket>> gone;  // (they came and nobody took them)
    if (listening_) {
      Lock lock(&lock_);
      closed_ = true;
      gone.swap(come_);
    }
    if (in_ && how != 1) {
      Lock lock(&in_->lock);
      in_->ignored = in_->ended = true;
    }
    if (out_ && how != 0 && !many_) {
      Lock lock(&out_->lock);
      out_->ended = true;
    }
    FileChanged();
    return in_ || out_ || listening_ ? 0 : -kENOTCONN;
  }

  int64_t Name(bool other, std::string* out) override {
    if (other && !out_ && !names_ && !log_) return -kENOTCONN;
    *out = other ? peer_ : name_;
    if (out->empty()) out->assign("\1\0", 2);
    return 0;
  }

  int64_t GetOption(int level, int name, std::string* out) override {
    if (level == 1 && name == 17) {  // SO_PEERCRED: ourselves
      const int who[3] = {g_pid, 10000, 10000};
      out->assign(reinterpret_cast<const char*>(who), sizeof who);
      return 0;
    }
    return level == 1 ? Put(out, name == 7 || name == 8 ? static_cast<int>(kMost) : 0) : -kENOPROTOOPT;
  }

  int Poll(int events) override {
    int ready = 0;
    if (listening_) {
      Lock lock(&lock_);
      return (closed_ ? kPollIn | kPollHup : come_.empty() ? 0 : kPollIn) & (events | kPollErr | kPollHup);
    }
    if (in_) {
      Lock lock(&in_->lock);
      if (!in_->pieces.empty()) ready |= kPollIn;
      if (in_->ended) ready |= kPollIn | kPollReadHup;
      if (in_->ended && (!out_ || out_->ended)) ready |= kPollHup;
    }
    if (out_) {
      Lock lock(&out_->lock);
      if (out_->size < kMost || out_->ignored) ready |= kPollOut;
    } else {
      ready |= kPollOut;
    }
    return ready & (events | kPollErr | kPollHup);
  }

 private:
  int64_t Find(const std::string& address, std::shared_ptr<UnixSocket>* out) {
    if (address.size() < 3) return -kEINVAL;
    std::string key = address.substr(2);
    if (key[0] != 0) {
      FileRef file;
      if (int64_t e = OpenPath(-100, key.c_str(), 0, 0, &file)) return e;
      key = file->path;
    }
    {
      Lock lock(&g_names_lock);
      auto it = g_names.find(key);
      if (it != g_names.end()) *out = it->second.lock();
    }
    if (*out == nullptr) return -kECONNREFUSED;
    return (*out)->type_ == type_ ? 0 : -kEPROTOTYPE;
  }

  static constexpr size_t kMost = 212992;
  SRWLOCK lock_ = SRWLOCK_INIT;
  std::deque<std::shared_ptr<UnixSocket>> come_;  // who connected to this name and was not taken yet
  std::string name_, peer_;                       // addresses, or nothing
  bool closed_ = false, many_ = false;            // many_: others write to the same place too
  std::shared_ptr<Pieces> in_, out_;
  std::string request_;
  bool log_ = false, names_ = false;
};

// ---- a socket of another process of the app

enum : uint32_t { kConnectIt = 1, kBindIt, kListenIt, kAcceptIt, kSendIt, kReceiveIt, kShutdownIt, kNameIt, kSetIt, kGetIt };

class RemoteSocket : public SocketFile {
 public:
  explicit RemoteSocket(RemoteLink link) : SocketFile(kUnix, kStream, 0), link_(std::move(link)) {}
  RemoteState* Elsewhere() override { return link_.get(); }

  int64_t ConnectTo(const std::string& address) override { return Tell(kConnectIt, 0, 0, address); }
  int64_t Bind(const std::string& address) override { return Tell(kBindIt, 0, 0, address); }
  int64_t Listen(int most) override { return Tell(kListenIt, most, 0, ""); }
  int64_t Shutdown(int how) override { return Tell(kShutdownIt, how, 0, ""); }
  int64_t SetOption(int level, int name, const std::string& value) override { return Tell(kSetIt, level, name, value); }
  int64_t AnyGetOption(int level, int name, std::string* out) override { return Tell(kGetIt, level, name, "", out); }
  int64_t Name(bool other, std::string* out) override { return Tell(kNameIt, other, 0, "", out); }

  int64_t Accept(FileRef* out, std::string* from) override {
    return link_.Until(kPollIn, MayWait(0), [&]() -> int64_t {
      Packet answer;
      const int64_t e = Tell(kAcceptIt, 0, 0, "", from, &answer);
      if (e == 0 && (*out = answer.GetFile()) == nullptr) return -kECONNRESET;
      return e;
    }, -kEINVAL, Deadline(receive_wait_));
  }

  int64_t Send(const void* data, uint64_t size, int flags, const std::string& to, const Files& files) override {
    return link_.Until(kPollOut, MayWait(flags), [&]() -> int64_t {
      Packet question = Words(kSendIt, flags | kMsgDontWait, 0, to), answer;
      question.Put(static_cast<const char*>(data), size);
      question.files = files;
      return link_.AskItsSort(question, &answer);
    }, -kEPIPE, Deadline(send_wait_));
  }

  int64_t Receive(void* data, uint64_t size, int flags, std::string* from, Files* files, bool* cut) override {
    size = std::min<uint64_t>(size, 1 << 20);
    return link_.Until(kPollIn, MayWait(flags), [&]() -> int64_t {
      Packet question = Words(kReceiveIt, flags | kMsgDontWait, static_cast<int>(size), ""), answer;
      const int64_t n = link_.AskItsSort(question, &answer);
      if (n < 0) return n;
      const bool shorter = answer.Get<bool>();
      const std::string who = answer.GetText();
      if (cut && shorter) *cut = true;
      if (from) *from = who;
      if (n > 0 && !answer.Get(data, std::min<uint64_t>(n, size))) return -kEIO;
      if (files) files->insert(files->end(), answer.files.begin(), answer.files.end());
      return n;
    }, 0, Deadline(receive_wait_));
  }

  int Poll(int events) override { return link_.Mask() & (events | kPollErr | kPollHup); }

 private:
  static Packet Words(uint32_t what, int a, int b, const std::string& text) {
    Packet p;
    p.Put(what);
    p.Put(a);
    p.Put(b);
    p.PutText(text);
    return p;
  }
  int64_t Tell(uint32_t what, int a, int b, const std::string& text, std::string* out = nullptr, Packet* all = nullptr) {
    Packet question = Words(what, a, b, text), answer;
    const int64_t result = link_.AskItsSort(question, &answer);
    if (out && result >= 0) *out = answer.GetText();
    if (all) *all = std::move(answer);
    return result;
  }
  RemoteLink link_;
};

// ---- the calls

#pragma pack(push, 8)
struct Message {
  uint64_t name;
  uint32_t name_size;
  uint64_t parts, part_count;
  uint64_t control, control_size;
  int flags;
};
struct Part {
  uint64_t base, size;
};
struct ControlHeader {
  uint64_t size;
  int level, type;
};
#pragma pack(pop)
static_assert(sizeof(Message) == 56 && sizeof(ControlHeader) == 16);

bool ReadBytes(uint64_t at, uint64_t size, std::string* out) {
  if (size > 1 << 20 || !Usable(at, size, kProtRead)) return false;
  out->assign(reinterpret_cast<const char*>(at), size);
  return true;
}

// As the calls do: no more than there is place for, but the true size.
bool WriteAddress(uint64_t at, uint64_t size_at, const std::string& address) {
  if (at == 0 || size_at == 0) return true;
  uint32_t place;
  if (!ReadGuest(size_at, &place)) return false;
  const uint64_t n = std::min<uint64_t>(place, address.size());
  if (!Usable(at, n, kProtWrite)) return false;
  memcpy(reinterpret_cast<void*>(at), address.data(), n);
  return WriteGuest(size_at, static_cast<uint32_t>(address.size()));
}

int64_t SendMessageOf(SocketFile* s, uint64_t at, int flags) {
  Message m;
  std::string to, data;
  if (!ReadGuest(at, &m)) return -kEFAULT;
  if (m.name != 0 && !ReadBytes(m.name, m.name_size, &to)) return -kEFAULT;
  if (m.part_count > 1024) return -kEMSGSIZE;
  if (!Usable(m.parts, m.part_count * sizeof(Part), kProtRead)) return -kEFAULT;
  const Part* parts = reinterpret_cast<const Part*>(m.parts);
  for (uint64_t i = 0; i < m.part_count; i++) {
    if (!Usable(parts[i].base, parts[i].size, kProtRead)) return -kEFAULT;
    data.append(reinterpret_cast<const char*>(parts[i].base), parts[i].size);
  }
  Files files;
  for (uint64_t c = m.control; m.control && c + sizeof(ControlHeader) <= m.control + m.control_size;) {
    ControlHeader h;
    if (!ReadGuest(c, &h)) return -kEFAULT;
    if (h.size < sizeof h || c + h.size > m.control + m.control_size) return -kEINVAL;
    if (h.level == 1 && h.type == 1) {  // SCM_RIGHTS: open files
      for (uint64_t at = c + sizeof h; at + 4 <= c + h.size; at += 4) {
        int fd;
        if (!ReadGuest(at, &fd)) return -kEFAULT;
        FileRef f = GetFile(fd);
        if (f == nullptr) return -kEBADF;
        files.push_back(f);
      }
    }
    c += (h.size + 7) & ~7ull;
  }
  return s->Send(data.data(), data.size(), flags, to, files);
}

int64_t ReceiveMessage(SocketFile* s, uint64_t at, int flags) {
  Message m;
  if (!ReadGuest(at, &m)) return -kEFAULT;
  if (m.part_count > 1024) return -kEMSGSIZE;
  if (!Usable(m.parts, m.part_count * sizeof(Part), kProtRead)) return -kEFAULT;
  const std::vector<Part> parts(reinterpret_cast<const Part*>(m.parts),
                                reinterpret_cast<const Part*>(m.parts) + m.part_count);
  uint64_t size = 0;
  for (const Part& p : parts) {
    if (!Usable(p.base, p.size, kProtWrite)) return -kEFAULT;
    size += p.size;
  }
  size = std::min<uint64_t>(size, 1 << 20);
  std::string data, from;
  Files files;
  bool cut = false;
  int64_t n;
  if (parts.size() == 1) {
    n = s->Receive(reinterpret_cast<void*>(parts[0].base), parts[0].size, flags, &from, &files, &cut);
  } else {
    data.resize(size);
    n = s->Receive(data.data(), size, flags, &from, &files, &cut);
    uint64_t done = 0;
    for (const Part& p : parts) {
      if (n <= 0 || done >= static_cast<uint64_t>(n)) break;
      const uint64_t k = std::min<uint64_t>(p.size, n - done);
      memcpy(reinterpret_cast<void*>(p.base), data.data() + done, k);
      done += k;
    }
  }
  if (n < 0) return n;
  if (m.name != 0) {
    const uint64_t k = std::min<uint64_t>(m.name_size, from.size());
    if (!Usable(m.name, k, kProtWrite)) return -kEFAULT;
    memcpy(reinterpret_cast<void*>(m.name), from.data(), k);
  }
  m.name_size = static_cast<uint32_t>(from.size());
  m.flags = cut ? kMsgTrunc : 0;
  uint64_t used = 0;
  if (!files.empty()) {
    const uint64_t place = m.control ? m.control_size : 0;
    const uint64_t fit = place < sizeof(ControlHeader) ? 0 : (place - sizeof(ControlHeader)) / 4;
    const uint64_t count = std::min<uint64_t>(fit, files.size());
    if (count < files.size()) m.flags |= 8;  // MSG_CTRUNC
    if (count) {
      const ControlHeader h = {sizeof h + count * 4, 1, 1};
      if (!WriteGuest(m.control, h)) return -kEFAULT;
      for (uint64_t i = 0; i < count; i++) {
        WriteGuest(m.control + sizeof h + i * 4, AddFile(files[i], flags & 0x40000000));
      }
      used = std::min(place, (h.size + 7) & ~7ull);
    }
  }
  m.control_size = used;
  return WriteGuest(at, m) ? n : -kEFAULT;
}

// ---- ping: a datagram socket of ICMP, which needs no rights in Linux.  Windows has a call for that.

class PingSocket : public SocketFile, public std::enable_shared_from_this<PingSocket> {
 public:
  PingSocket(int family) : SocketFile(family, kDatagram, family == kInet ? 1 : 58) {
    path = "socket:[3]";
    static LONG last = static_cast<LONG>(GetCurrentProcessId());
    number_ = static_cast<uint16_t>(InterlockedIncrement(&last) % 60000 + 1024);
  }

  int64_t ConnectTo(const std::string& address) override {
    if (!Known(address)) return -kEINVAL;
    Lock lock(&lock_);
    peer_ = address;
    return 0;
  }
  // The port of the address is the number in the messages.
  int64_t Bind(const std::string& address) override {
    if (!Known(address)) return -kEINVAL;
    uint16_t port;
    memcpy(&port, &address[2], 2);
    if (port != 0) number_ = ntohs(port);
    return 0;
  }
  int64_t Shutdown(int) override { return 0; }
  int64_t Name(bool other, std::string* out) override {
    Lock lock(&lock_);
    if (other && peer_.empty()) return -kENOTCONN;
    *out = other ? peer_ : Address(std::string(family_ == kInet ? 4 : 16, 0), number_, 0);
    return 0;
  }
  int64_t SetOption(int level, int name, const std::string& value) override {
    const bool lives = (level == 0 && name == 2) || (level == 41 && name == 16);  // IP_TTL, IPV6_UNICAST_HOPS
    if (lives && value.size() >= 4) {
      int hops;
      memcpy(&hops, value.data(), 4);
      if (hops != -1 && (hops < 1 || hops > 255)) return -kEINVAL;
      hops_ = hops == -1 ? 64 : hops;
    }
    return 0;
  }
  int64_t GetOption(int level, int name, std::string* out) override {
    if (level == 1 && (name == 7 || name == 8)) return Put(out, 212992);
    if (level == 1 && name == 4) return Put(out, 0);  // SO_ERROR
    if ((level == 0 && name == 2) || (level == 41 && name == 16)) return Put(out, hops_);
    return -kENOPROTOOPT;
  }

  int64_t Send(const void* data, uint64_t size, int, const std::string& to, const Files&) override {
    const uint8_t* d = static_cast<const uint8_t*>(data);
    auto ask = std::make_unique<Ask>();
    {
      Lock lock(&lock_);
      ask->to = to.empty() ? peer_ : to;
    }
    if (ask->to.empty()) return -kEDESTADDRREQ;
    if (size < 8 || !Known(ask->to) || d[0] != (family_ == kInet ? 8 : 128) || d[1] != 0) return -kEINVAL;
    if (size > 65000) return -kEMSGSIZE;
    memcpy(&ask->sequence, d + 6, 2);
    ask->data.assign(reinterpret_cast<const char*>(d) + 8, size - 8);
    ask->from = shared_from_this();
    ask->hops = hops_;
    if (!QueueUserWorkItem(Run, ask.get(), WT_EXECUTELONGFUNCTION)) return -kENOMEM;
    ask.release();
    return size;
  }

  int64_t Receive(void* data, uint64_t size, int flags, std::string* from, Files*, bool* cut) override {
    return Wait(MayWait(flags), Deadline(receive_wait_), [&]() -> int64_t {
      Lock lock(&lock_);
      if (come_.empty()) return -kEAGAIN;
      const Answer& a = come_.front();
      const size_t n = std::min<size_t>(size, a.data.size());
      memcpy(data, a.data.data(), n);
      if (from) *from = a.from;
      if (cut) *cut = n < a.data.size();
      if (!(flags & kMsgPeek)) come_.pop_front();
      return n;
    });
  }
  int Poll(int events) override {
    Lock lock(&lock_);
    return (come_.empty() ? kPollOut : kPollIn | kPollOut) & events;
  }

 private:
  struct Answer {
    std::string from, data;
  };
  struct Ask {
    std::shared_ptr<PingSocket> from;
    std::string to, data;
    uint16_t sequence;
    int hops;
  };

  bool Known(const std::string& address) const {
    uint16_t family = 0;
    if (address.size() >= 2) memcpy(&family, address.data(), 2);
    return family == family_ && address.size() >= (family_ == kInet ? 16 : 28);
  }
  std::string Address(const std::string& bytes, uint16_t port, uint32_t scope) const {
    std::string out(family_ == kInet ? 16 : 28, 0);
    const uint16_t family = static_cast<uint16_t>(family_), wire = htons(port);
    memcpy(&out[0], &family, 2);
    memcpy(&out[2], &wire, 2);
    memcpy(&out[family_ == kInet ? 4 : 8], bytes.data(), bytes.size());
    if (family_ == kInet6) memcpy(&out[24], &scope, 4);
    return out;
  }

  // An answer that does not come is silence, as in Linux.
  static DWORD WINAPI Run(void* given) {
    constexpr DWORD kPatience = 20000;
    const std::unique_ptr<Ask> ask(static_cast<Ask*>(given));
    PingSocket& s = *ask->from;
    IP_OPTION_INFORMATION options = {};
    options.Ttl = static_cast<UCHAR>(ask->hops);
    std::string room(sizeof(ICMPV6_ECHO_REPLY) + sizeof(ICMP_ECHO_REPLY) + ask->data.size() + 64, 0);
    const WORD size = static_cast<WORD>(ask->data.size());
    std::string who, data;
    if (s.family_ == kInet) {
      const HANDLE icmp = IcmpCreateFile();
      if (icmp == INVALID_HANDLE_VALUE) return s.Fails(GetLastError());
      uint32_t to;
      memcpy(&to, &ask->to[4], 4);
      const DWORD count = IcmpSendEcho(icmp, to, ask->data.data(), size, &options, room.data(), static_cast<DWORD>(room.size()), kPatience);
      const DWORD error = count ? 0 : GetLastError();
      IcmpCloseHandle(icmp);
      if (error == ERROR_ACCESS_DENIED) return s.Fails(error);
      const ICMP_ECHO_REPLY& a = *reinterpret_cast<const ICMP_ECHO_REPLY*>(room.data());
      if (count == 0 || a.Status != IP_SUCCESS) return 0;
      who = s.Address({reinterpret_cast<const char*>(&a.Address), 4}, 0, 0);
      data.assign(static_cast<const char*>(a.Data), a.DataSize);
    } else {
      const HANDLE icmp = Icmp6CreateFile();
      if (icmp == INVALID_HANDLE_VALUE) return s.Fails(GetLastError());
      sockaddr_in6 any = {}, to = {};
      any.sin6_family = to.sin6_family = AF_INET6;
      memcpy(&to.sin6_addr, &ask->to[8], 16);
      memcpy(&to.sin6_scope_id, &ask->to[24], 4);
      const DWORD count = Icmp6SendEcho2(icmp, nullptr, nullptr, nullptr, &any, &to, ask->data.data(), size, &options,
                                         room.data(), static_cast<DWORD>(room.size()), kPatience);
      const DWORD error = count ? 0 : GetLastError();
      IcmpCloseHandle(icmp);
      if (error == ERROR_ACCESS_DENIED) return s.Fails(error);
      const ICMPV6_ECHO_REPLY& a = *reinterpret_cast<const ICMPV6_ECHO_REPLY*>(room.data());
      if (count == 0 || a.Status != IP_SUCCESS) return 0;
      // Windows packs IPV6_ADDRESS_EX, but the header of MinGW does not: the port, the flow, the address and the scope.
      uint32_t scope;
      memcpy(&scope, room.data() + 22, 4);
      who = s.Address({room.data() + 6, 16}, 0, scope);
      data.assign(room.data() + sizeof a, std::min(ask->data.size(), room.size() - sizeof a));
    }
    std::string message(8, 0);
    message[0] = static_cast<char>(s.family_ == kInet ? 0 : 129);
    const uint16_t number = htons(s.number_);
    memcpy(&message[4], &number, 2);
    memcpy(&message[6], &ask->sequence, 2);
    message += data;
    if (s.family_ == kInet) {  // (Windows has looked at the sum of the real message)
      uint32_t sum = 0;
      for (size_t i = 0; i < message.size(); i++) sum += static_cast<uint8_t>(message[i]) << (i % 2 ? 0 : 8);
      while (sum >> 16) sum = (sum & 0xFFFF) + (sum >> 16);
      const uint16_t wire = htons(static_cast<uint16_t>(~sum));
      memcpy(&message[2], &wire, 2);
    }
    {
      Lock lock(&s.lock_);
      s.come_.push_back({who, message});
    }
    FileChanged();
    return 0;
  }
  DWORD Fails(DWORD error) {
    Log("Windows lets nobody ping from here: error %lu", error);
    return 0;
  }

  SRWLOCK lock_ = SRWLOCK_INIT;
  std::deque<Answer> come_;
  std::string peer_;
  uint16_t number_;
  int hops_ = 64;
};

// ---- networks: what getifaddrs asks

constexpr int kNetlink = 16;

struct Network {
  int index;
  std::string name, address;  // address: of the hardware
  uint32_t flags, mtu;
  bool loopback;
  struct One {
    int family, prefix;
    std::string bytes;
  };
  std::vector<One> addresses;
};

std::vector<Network> Networks() {
  std::vector<Network> out;
  ULONG size = 32768;
  std::vector<char> data;
  IP_ADAPTER_ADDRESSES* all;
  ULONG error;
  do {
    data.resize(size);
    all = reinterpret_cast<IP_ADAPTER_ADDRESSES*>(data.data());
    error = GetAdaptersAddresses(AF_UNSPEC, GAA_FLAG_SKIP_ANYCAST | GAA_FLAG_SKIP_MULTICAST | GAA_FLAG_SKIP_DNS_SERVER |
                                                GAA_FLAG_SKIP_FRIENDLY_NAME, nullptr, all, &size);
  } while (error == ERROR_BUFFER_OVERFLOW);
  if (error != NO_ERROR) return out;
  int cards = 0;
  for (; all; all = all->Next) {
    if (all->OperStatus != IfOperStatusUp) continue;
    Network n;
    n.loopback = all->IfType == IF_TYPE_SOFTWARE_LOOPBACK;
    // (The number that Windows knows too, for multicast.  Its own loopback is always 1, as on Linux.)
    n.index = n.loopback ? 1 : static_cast<int>(all->IfIndex ? all->IfIndex : all->Ipv6IfIndex);
    // Apps know the first network of a phone by this name.
    n.name = n.loopback ? "lo" : "wlan" + std::to_string(cards++);
    n.address.assign(reinterpret_cast<char*>(all->PhysicalAddress), all->PhysicalAddressLength);
    n.flags = n.loopback ? 0x10049 : 0x11043;  // UP, RUNNING, LOWER_UP; LOOPBACK, or BROADCAST and MULTICAST
    n.mtu = std::min<ULONG>(all->Mtu, 65536);
    for (IP_ADAPTER_UNICAST_ADDRESS* u = all->FirstUnicastAddress; u; u = u->Next) {
      const sockaddr* a = u->Address.lpSockaddr;
      if (a->sa_family == AF_INET) {
        n.addresses.push_back({kInet, u->OnLinkPrefixLength,
                               {reinterpret_cast<const char*>(&reinterpret_cast<const sockaddr_in*>(a)->sin_addr), 4}});
      } else if (a->sa_family == AF_INET6) {
        n.addresses.push_back({kInet6, u->OnLinkPrefixLength,
                               {reinterpret_cast<const char*>(&reinterpret_cast<const sockaddr_in6*>(a)->sin6_addr), 16}});
      }
    }
    out.push_back(std::move(n));
  }
  return out;
}

class Netlink : public SocketFile {
 public:
  explicit Netlink(int type) : SocketFile(kNetlink, type, 0) { path = "socket:[2]"; }

  int64_t Bind(const std::string&) override { return 0; }
  int64_t ConnectTo(const std::string&) override { return 0; }
  int64_t Shutdown(int) override { return 0; }
  int64_t Name(bool, std::string* out) override {
    const uint32_t address[3] = {kNetlink, static_cast<uint32_t>(g_pid), 0};
    out->assign(reinterpret_cast<const char*>(address), sizeof address);
    return 0;
  }

  int64_t Send(const void* data, uint64_t size, int, const std::string&, const Files&) override {
    Header h;
    if (size < sizeof h) return -kEINVAL;
    memcpy(&h, data, sizeof h);
    std::string all;
    if (h.type == 18 || h.type == 22) {  // RTM_GETLINK, RTM_GETADDR
      for (const Network& n : Networks()) {
        if (h.type == 18) {
          std::string body(16, 0);
          const uint16_t kind = n.loopback ? 772 : 1;
          memcpy(&body[2], &kind, 2);
          memcpy(&body[4], &n.index, 4);
          memcpy(&body[8], &n.flags, 4);
          Attribute(&body, 3, n.name + '\0');
          Attribute(&body, 1, n.address.empty() ? std::string(6, 0) : n.address);
          Attribute(&body, 2, std::string(6, n.loopback ? 0 : -1));
          Attribute(&body, 4, {reinterpret_cast<const char*>(&n.mtu), 4});
          Attribute(&body, 16, std::string(1, 6));
          Message(&all, 16, h, body);
          continue;
        }
        for (const Network::One& a : n.addresses) {
          std::string body = {static_cast<char>(a.family), static_cast<char>(a.prefix), static_cast<char>(0x80), 0};
          const bool local = a.family == kInet6 && static_cast<uint8_t>(a.bytes[0]) == 0xFE;
          body[3] = static_cast<char>(n.loopback ? 254 : local ? 253 : 0);
          body.append(reinterpret_cast<const char*>(&n.index), 4);
          Attribute(&body, 1, a.bytes);
          if (a.family == kInet) {
            Attribute(&body, 2, a.bytes);
            if (!n.loopback) {
              uint32_t ip;
              memcpy(&ip, a.bytes.data(), 4);
              ip |= htonl(a.prefix >= 32 ? 0 : ~0u >> a.prefix);
              Attribute(&body, 4, {reinterpret_cast<const char*>(&ip), 4});
            }
            Attribute(&body, 3, n.name + '\0');
          }
          Message(&all, 20, h, body);
        }
      }
      Message(&all, 3, h, std::string(4, 0));
    } else {
      const int error = -kEOPNOTSUPP;
      std::string body(reinterpret_cast<const char*>(&error), 4);
      body.append(reinterpret_cast<const char*>(&h), sizeof h);
      Message(&all, 2, h, body);
    }
    Lock lock(&lock_);
    answer_ += all;
    FileChanged();
    return size;
  }

  // As many whole messages as fit.
  int64_t Receive(void* data, uint64_t size, int flags, std::string* from, Files*, bool* cut) override {
    if (from) {
      const uint32_t kernel[3] = {kNetlink, 0, 0};
      from->assign(reinterpret_cast<const char*>(kernel), sizeof kernel);
    }
    return Wait(MayWait(flags), Deadline(receive_wait_), [&]() -> int64_t {
      Lock lock(&lock_);
      if (answer_.empty()) return -kEAGAIN;
      size_t n = 0;
      while (n < answer_.size()) {
        uint32_t next;
        memcpy(&next, &answer_[n], 4);
        next = (next + 3) & ~3u;
        if (n + next > size) break;
        n += next;
      }
      if (n == 0) {
        n = std::min<size_t>(size, answer_.size());
        if (cut) *cut = true;
      }
      memcpy(data, answer_.data(), n);
      if (!(flags & kMsgPeek)) answer_.erase(0, n);
      return n;
    });
  }
  int Poll(int events) override {
    Lock lock(&lock_);
    return (answer_.empty() ? 4 : 5) & events;
  }

 private:
  struct Header {
    uint32_t size;
    uint16_t type, flags;
    uint32_t number, from;
  };
  static void Attribute(std::string* to, uint16_t type, const std::string& value) {
    const uint16_t head[2] = {static_cast<uint16_t>(4 + value.size()), type};
    to->append(reinterpret_cast<const char*>(head), 4);
    *to += value;
    to->resize((to->size() + 3) & ~size_t{3});
  }
  static void Message(std::string* to, uint16_t type, const Header& question, const std::string& body) {
    const Header h = {static_cast<uint32_t>(sizeof h + body.size()), type, static_cast<uint16_t>(type == 2 ? 0 : 2),
                      question.number, static_cast<uint32_t>(g_pid)};
    to->append(reinterpret_cast<const char*>(&h), sizeof h);
    *to += body;
    to->resize((to->size() + 3) & ~size_t{3});
  }
  SRWLOCK lock_ = SRWLOCK_INIT;
  std::string answer_;
};

// struct ifreq: a name of 16 bytes, and then what is asked about.
int64_t AskNetwork(uint64_t request, uint64_t argument) {
  char q[40];
  if (!ReadGuest(argument, &q)) return -kEFAULT;
  int index;
  memcpy(&index, q + 16, 4);
  q[15] = 0;
  for (const Network& n : Networks()) {
    if (request == 0x8910 ? n.index != index : n.name != q) continue;
    memset(q + 16, 0, 24);
    switch (request) {
      case 0x8910:  // SIOCGIFNAME
        memset(q, 0, 16);
        memcpy(q, n.name.data(), std::min<size_t>(15, n.name.size()));
        memcpy(q + 16, &n.index, 4);
        break;
      case 0x8913: memcpy(q + 16, &n.flags, 2); break;
      case 0x8921: memcpy(q + 16, &n.mtu, 4); break;
      case 0x8933: memcpy(q + 16, &n.index, 4); break;
      case 0x8915:  // SIOCGIFADDR
        q[16] = kInet;
        for (const Network::One& a : n.addresses) {
          if (a.family == kInet) memcpy(q + 20, a.bytes.data(), 4);
        }
        break;
      case 0x8927:  // SIOCGIFHWADDR: apps do not learn it on a phone either
        q[16] = 1;
        break;
    }
    return WriteGuest(argument, q) ? 0 : -kEFAULT;
  }
  return -19;  // ENODEV
}

}  // namespace

int64_t SocketCall(int number, uint64_t a, uint64_t b, uint64_t c, uint64_t d, uint64_t e, uint64_t f) {
  const int fd = static_cast<int>(a);
  FileRef file, other;
  if (number == 41 || number == 53) {  // socket, socketpair
    const int type = b & 0xF, kind = 2 | (b & kNonBlock);
    const bool on_exec = b & 02000000;
    if (a == kNetlink && number == 41) {
      if (c != 0) return -kEPROTONOSUPPORT;  // NETLINK_ROUTE
      file = std::make_shared<Netlink>(type);
      file->flags = kind;
      return AddFile(file, on_exec);
    }
    if (type != kStream && type != kDatagram && type != kSeqPacket) return -kESOCKTNOSUPPORT;
    if (number == 53) {
      if (a != kUnix) return -kEOPNOTSUPP;
      UnixSocket::Pair(type, &file, &other);
      file->flags = other->flags = kind;
      const int fds[2] = {AddFile(file, on_exec), AddFile(other, on_exec)};
      return WriteGuest(d, fds) ? 0 : -kEFAULT;
    }
    if (a == kUnix) {
      file = std::make_shared<UnixSocket>(type);
    } else if (a == kInet || a == kInet6) {
      if (type == kSeqPacket) return -kESOCKTNOSUPPORT;
      if (type == kDatagram && c == (a == kInet ? 1u : 58u)) {
        file = std::make_shared<PingSocket>(static_cast<int>(a));
        file->flags = kind;
        return AddFile(file, on_exec);
      }
      if (c != 0 && c != (type == kStream ? 6 : 17)) return -kEPROTONOSUPPORT;
      if (int64_t error = InetSocket::Make(fd, type, 0, INVALID_SOCKET, &file)) return error;
    } else {
      return -kEAFNOSUPPORT;
    }
    file->flags = kind;
    return AddFile(file, on_exec);
  }
  file = GetFile(fd);
  if (file == nullptr) return -kEBADF;
  SocketFile* s = dynamic_cast<SocketFile*>(file.get());
  if (s == nullptr) return -kENOTSOCK;
  std::string text;
  int64_t n;
  switch (number) {
    case 42:
    case 49:
      if (c < 2 || c > 128) return -kEINVAL;
      if (!ReadBytes(b, c, &text)) return -kEFAULT;
      return number == 42 ? s->ConnectTo(text) : s->Bind(text);
    case 43:
    case 288: {
      const int flags = number == 288 ? static_cast<int>(d) : 0;
      if ((n = s->Accept(&other, &text))) return n;
      other->flags = 2 | (flags & kNonBlock);
      if (!WriteAddress(b, c, text)) return -kEFAULT;
      return AddFile(other, flags & 02000000);
    }
    case 44:
      if (!Usable(b, c, kProtRead)) return -kEFAULT;
      if (e != 0 && !ReadBytes(e, std::min<uint64_t>(f, 128), &text)) return -kEFAULT;
      return s->Send(reinterpret_cast<void*>(b), c, static_cast<int>(d), text, {});
    case 45: {
      bool cut = false;
      if (!Usable(b, c, kProtWrite)) return -kEFAULT;
      n = s->Receive(reinterpret_cast<void*>(b), c, static_cast<int>(d), &text, nullptr, &cut);
      if (n >= 0 && !WriteAddress(e, f, text)) return -kEFAULT;
      return n;
    }
    case 46: return SendMessageOf(s, b, static_cast<int>(c));
    case 47: return ReceiveMessage(s, b, static_cast<int>(c));
    case 299:
    case 307: {
      constexpr uint64_t kSize = sizeof(Message) + 8;
      uint64_t done = 0;
      for (; done < std::min<uint64_t>(c, 1024); done++) {
        const uint64_t at = b + done * kSize;
        // (once there is something, only what is there already)
        const int flags = static_cast<int>(d) | (done && number == 299 ? kMsgDontWait : 0);
        n = number == 307 ? SendMessageOf(s, at, flags) : ReceiveMessage(s, at, flags);
        if (n < 0) return done ? static_cast<int64_t>(done) : n;
        if (!WriteGuest(at + sizeof(Message), static_cast<uint32_t>(n))) return -kEFAULT;
      }
      return done;
    }
    case 48: return b > 2 ? -kEINVAL : s->Shutdown(static_cast<int>(b));
    case 50: return s->Listen(static_cast<int>(b));
    case 51:
    case 52:
      if ((n = s->Name(number == 52, &text))) return n;
      return WriteAddress(b, c, text) ? 0 : -kEFAULT;
    case 54:
      if (!ReadBytes(d, static_cast<uint32_t>(e), &text)) return -kEFAULT;
      return s->AnySetOption(static_cast<int>(b), static_cast<int>(c), text);
    case 55: {
      uint32_t place;
      if (!ReadGuest(e, &place)) return -kEFAULT;
      if ((n = s->AnyGetOption(static_cast<int>(b), static_cast<int>(c), &text))) return n;
      const uint32_t size = std::min<uint32_t>(place, static_cast<uint32_t>(text.size()));
      if (!Usable(d, size, kProtWrite)) return -kEFAULT;
      memcpy(reinterpret_cast<void*>(d), text.data(), size);
      return WriteGuest(e, size) ? 0 : -kEFAULT;
    }
  }
  return -kENOSYS;
}

FileRef NewRemoteSocket(RemoteLink link) { return std::make_shared<RemoteSocket>(std::move(link)); }

// For the RemoteSocket that another process has of this one.
int64_t AnswerSocket(File* file, Packet& question, Packet* answer) {
  SocketFile* s = dynamic_cast<SocketFile*>(file);
  const uint32_t what = question.Get<uint32_t>();
  const int a = question.Get<int>(), b = question.Get<int>();
  const std::string text = question.GetText();
  if (s == nullptr || !question.good) return -kEINVAL;
  std::string out;
  int64_t result = -kEINVAL;
  switch (what) {
    case kConnectIt: return s->ConnectTo(text);
    case kBindIt: return s->Bind(text);
    case kListenIt: return s->Listen(a);
    case kShutdownIt: return s->Shutdown(a);
    case kSetIt: return s->SetOption(a, b, text);
    case kGetIt:  // (3: which type it is, of which only this process knows)
      result = s->AnyGetOption(a, b, &out);
      break;
    case kNameIt:
      result = s->Name(a, &out);
      break;
    case kAcceptIt: {
      FileRef other;
      result = s->Accept(&other, &out);
      if (result == 0) answer->files.push_back(other);
      break;
    }
    case kSendIt: return s->Send(question.bytes.data() + question.at, question.bytes.size() - question.at, a, text, question.files);
    case kReceiveIt: {
      std::string data(std::min<uint32_t>(b, 1 << 20), 0);
      bool cut = false;
      result = s->Receive(data.data(), data.size(), a, &out, &answer->files, &cut);
      if (result < 0) return result;
      answer->Put(cut);
      answer->PutText(out);
      answer->Put(data.data(), result);
      return result;
    }
  }
  if (result >= 0) answer->PutText(out);
  return result;
}

namespace {
// What the network with this address has besides: lines with the routers ("via"), the servers for names ("dns") and
// the one that gave out the address ("dhcp").
std::string Neighbors(const sockaddr_storage& own) {
  std::string out;
  ULONG size = 32768, error;
  std::vector<uint64_t> data;
  IP_ADAPTER_ADDRESSES* all;
  do {
    data.resize(size / 8 + 1);
    all = reinterpret_cast<IP_ADAPTER_ADDRESSES*>(data.data());
    error = GetAdaptersAddresses(AF_UNSPEC, GAA_FLAG_SKIP_ANYCAST | GAA_FLAG_SKIP_MULTICAST | GAA_FLAG_SKIP_FRIENDLY_NAME |
                                                GAA_FLAG_INCLUDE_GATEWAYS, nullptr, all, &size);
  } while (error == ERROR_BUFFER_OVERFLOW);
  if (error != NO_ERROR) return out;
  const auto bytes = [](const sockaddr* a) {
    if (a->sa_family == AF_INET) return std::string(reinterpret_cast<const char*>(&reinterpret_cast<const sockaddr_in*>(a)->sin_addr), 4);
    return std::string(reinterpret_cast<const char*>(&reinterpret_cast<const sockaddr_in6*>(a)->sin6_addr), 16);
  };
  const auto add = [&](const char* what, const SOCKET_ADDRESS& at) {
    const sockaddr* a = at.lpSockaddr;
    if (a == nullptr || (a->sa_family != AF_INET && a->sa_family != AF_INET6)) return;
    if (a->sa_family == AF_INET6) {
      // (Windows names three addresses that nobody has where it knows no server.)
      const in6_addr& six = reinterpret_cast<const sockaddr_in6*>(a)->sin6_addr;
      if (IN6_IS_ADDR_SITELOCAL(&six) || IN6_IS_ADDR_UNSPECIFIED(&six)) return;
    }
    char text[INET6_ADDRSTRLEN] = "";
    if (inet_ntop(a->sa_family, bytes(a).data(), text, sizeof text)) out += std::string("\n") + what + " " + text;
  };
  const std::string mine = bytes(reinterpret_cast<const sockaddr*>(&own));
  for (; all; all = all->Next) {
    bool here = false;
    for (IP_ADAPTER_UNICAST_ADDRESS* u = all->FirstUnicastAddress; u; u = u->Next) here |= bytes(u->Address.lpSockaddr) == mine;
    if (!here) continue;
    for (IP_ADAPTER_GATEWAY_ADDRESS* g = all->FirstGatewayAddress; g; g = g->Next) add("via", g->Address);
    for (IP_ADAPTER_DNS_SERVER_ADDRESS* d = all->FirstDnsServerAddress; d; d = d->Next) add("dns", d->Address);
    if (all->Flags & IP_ADAPTER_DHCP_ENABLED) add("dhcp", all->Dhcpv4Server);
    break;
  }
  return out;
}
}  // namespace

bool OwnAddress(std::string* out) {
  Start();
  for (const int family : {AF_INET, AF_INET6}) {
    const SOCKET s = WSASocketW(family, SOCK_DGRAM, IPPROTO_UDP, nullptr, 0, WSA_FLAG_NO_HANDLE_INHERIT);
    if (s == INVALID_SOCKET) continue;
    sockaddr_storage to = {}, own = {};
    int size = family == AF_INET ? sizeof(sockaddr_in) : sizeof(sockaddr_in6), own_size = sizeof own;
    to.ss_family = static_cast<ADDRESS_FAMILY>(family);
    // (Connecting a datagram socket only asks Windows for the way there.)
    if (family == AF_INET) {
      auto* four = reinterpret_cast<sockaddr_in*>(&to);
      four->sin_port = htons(53);
      inet_pton(AF_INET, "8.8.8.8", &four->sin_addr);
    } else {
      auto* six = reinterpret_cast<sockaddr_in6*>(&to);
      six->sin6_port = htons(53);
      inet_pton(AF_INET6, "2001:4860:4860::8888", &six->sin6_addr);
    }
    const bool found = connect(s, reinterpret_cast<sockaddr*>(&to), size) == 0 &&
                       getsockname(s, reinterpret_cast<sockaddr*>(&own), &own_size) == 0;
    closesocket(s);
    if (!found) continue;
    char text[INET6_ADDRSTRLEN] = "";
    if (family == AF_INET) {
      const in_addr& a = reinterpret_cast<sockaddr_in*>(&own)->sin_addr;
      const uint32_t number = ntohl(a.s_addr);
      if (number == 0 || number >> 24 == 127) continue;
      inet_ntop(AF_INET, &a, text, sizeof text);
    } else {
      const in6_addr& a = reinterpret_cast<sockaddr_in6*>(&own)->sin6_addr;
      if (IN6_IS_ADDR_UNSPECIFIED(&a) || IN6_IS_ADDR_LOOPBACK(&a)) continue;
      inet_ntop(AF_INET6, &a, text, sizeof text);
    }
    *out = text + Neighbors(own);
    return true;
  }
  return false;
}
