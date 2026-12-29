// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// The proxy that Windows is set to: apps go to the internet the way that browsers of this computer do, also when an
// internet filter or a workplace is that way.  It is one server, or a script (PAC) that says it for each address; the
// address of the script is in the settings, or the network says it (WPAD).  WinHTTP finds and runs scripts.
//
// This is asked outside of boxes.  framework/java/engine/Connection.java gives it to the app as Android does.

#include "engine.h"

#include <winhttp.h>
#include <winsock2.h>
#include <iphlpapi.h>
#include <ws2tcpip.h>

#include <set>

namespace {

constexpr wchar_t kSettings[] = L"Software\\Microsoft\\Windows\\CurrentVersion\\Internet Settings";

std::string Utf8(const wchar_t* w) {
  if (!w) return "";
  std::string s(WideCharToMultiByte(CP_UTF8, 0, w, -1, nullptr, 0, nullptr, nullptr), 0);
  WideCharToMultiByte(CP_UTF8, 0, w, -1, s.data(), static_cast<int>(s.size()), nullptr, nullptr);
  if (!s.empty()) s.pop_back();
  return s;
}
std::wstring Wide(const std::string& s) {
  std::wstring w(MultiByteToWideChar(CP_UTF8, 0, s.data(), static_cast<int>(s.size()), nullptr, 0), 0);
  MultiByteToWideChar(CP_UTF8, 0, s.data(), static_cast<int>(s.size()), w.data(), static_cast<int>(w.size()));
  return w;
}

std::vector<std::string> Split(const std::string& text, const char* at) {
  std::vector<std::string> out;
  for (size_t start = 0; start < text.size();) {
    const size_t end = std::min(text.find_first_of(at, start), text.size());
    if (end > start) out.push_back(text.substr(start, end - start));
    start = end + 1;
  }
  return out;
}

struct Server {
  std::string host;
  int port = 0;
};

// "http://name:8080", "name:8080", "[::1]:8080" or "name"
bool Read(std::string text, Server* out) {
  if (const size_t scheme = text.find("://"); scheme != std::string::npos) text.erase(0, scheme + 3);
  text = text.substr(0, text.find('/'));
  const size_t colon = text.rfind(':'), bracket = text.rfind(']');
  const bool port = colon != std::string::npos && (bracket == std::string::npos || colon > bracket) &&
                    (bracket != std::string::npos || text.find(':') == colon);
  out->host = port ? text.substr(0, colon) : text;
  out->port = port ? atoi(text.c_str() + colon + 1) : 80;
  if (out->host.size() > 2 && out->host.front() == '[') out->host = out->host.substr(1, out->host.size() - 2);
  return !out->host.empty() && out->port > 0 && out->port < 65536 && out->host.find_first_of(" \t\n") == std::string::npos;
}

// Windows may have a server for each kind of address, and Android has one for all.  The one for secure pages is asked most.
bool Chosen(const std::string& list, Server* out) {
  std::string http, any;
  for (const std::string& one : Split(list, "; ")) {
    const size_t is = one.find('=');
    if (is == std::string::npos) any = any.empty() ? one : any;
    else if (one.compare(0, is, "https") == 0) return Read(one.substr(is + 1), out);
    else if (one.compare(0, is, "http") == 0) http = one.substr(is + 1);
  }
  if (!http.empty() || !any.empty()) return Read(http.empty() ? any : http, out);
  if (!list.empty()) Log("Windows has a proxy of a kind that Android does not know");
  return false;
}

bool IsHere(const std::string& host) {
  in_addr four;
  in6_addr six;
  if (inet_pton(AF_INET, host.c_str(), &four) == 1) return ntohl(four.s_addr) >> 24 == 127;
  if (inet_pton(AF_INET6, host.c_str(), &six) == 1) return IN6_IS_ADDR_LOOPBACK(&six);
  return _stricmp(host.c_str(), "localhost") == 0;
}

SRWLOCK g_lock = SRWLOCK_INIT;
std::set<int> g_here;       // ports of proxies on this computer that Windows or its script named
bool g_looks = false;       // for a script that the network has
bool g_looked = false;      // and that is done
std::string g_found;        // the address of that script
HANDLE g_done;
int g_round;                // how often that was done

void Name(const Server& server) {
  if (!IsHere(server.host)) return;
  Lock lock(&g_lock);
  g_here.insert(server.port);
}

HINTERNET Session() {
  static const HINTERNET session = WinHttpOpen(L"Mozilla/5.0", WINHTTP_ACCESS_TYPE_NO_PROXY, WINHTTP_NO_PROXY_NAME, WINHTTP_NO_PROXY_BYPASS, 0);
  return session;
}

// (It takes seconds when there is none, so nobody waits for it.)
DWORD WINAPI Look(void*) {
  wchar_t* url = nullptr;
  const bool good = WinHttpDetectAutoProxyConfigUrl(WINHTTP_AUTO_DETECT_TYPE_DHCP | WINHTTP_AUTO_DETECT_TYPE_DNS_A, &url);
  Lock lock(&g_lock);
  g_found = good ? Utf8(url) : "";
  if (url) GlobalFree(url);
  g_looks = false;
  g_looked = true;
  g_round++;
  SetEvent(g_done);
  return 0;
}

std::string Clean(std::string s) {
  s.erase(std::remove_if(s.begin(), s.end(), [](char c) { return c == '\t' || c == '\n' || c == '\r'; }), s.end());
  return s;
}

// What it is now:  "none", "script <address>" or "server <host> <port> <what goes without it>", with tabs between them.
std::string Now() {
  WINHTTP_CURRENT_USER_IE_PROXY_CONFIG is = {};
  if (!WinHttpGetIEProxyConfigForCurrentUser(&is)) return "none";
  const std::string script = Clean(Utf8(is.lpszAutoConfigUrl)), list = Clean(Utf8(is.lpszProxy)), without = Clean(Utf8(is.lpszProxyBypass));
  for (wchar_t* one : {is.lpszAutoConfigUrl, is.lpszProxy, is.lpszProxyBypass}) if (one) GlobalFree(one);
  // In the order of Windows: what the network says, the script of the settings, the server of the settings.
  if (is.fAutoDetect) {
    Lock lock(&g_lock);
    if (!g_looked && !g_looks) {
      g_looks = true;
      ResetEvent(g_done);
      if (const HANDLE thread = CreateThread(nullptr, 0, Look, nullptr, 0, nullptr)) CloseHandle(thread);
      else g_looks = false;
    }
    if (!g_found.empty()) return "script\t" + g_found;
  }
  if (!script.empty()) return "script\t" + script;
  Server server;
  if (!Chosen(list, &server)) return "none";
  Name(server);
  return "server\t" + server.host + "\t" + std::to_string(server.port) + "\t" + without;
}

}  // namespace

// Answers when it is something else than `last`: at once the first time, and later when somebody changes it.
int64_t ProxyIs(const std::string& last, std::string* answer) {
  {
    Lock lock(&g_lock);
    if (!g_done) g_done = CreateEventW(nullptr, TRUE, FALSE, nullptr);
  }
  HKEY key = nullptr;
  if (RegOpenKeyExW(HKEY_CURRENT_USER, kSettings, 0, KEY_NOTIFY, &key) != ERROR_SUCCESS) key = nullptr;
  const HANDLE changed = CreateEventW(nullptr, FALSE, FALSE, nullptr), moved = CreateEventW(nullptr, TRUE, FALSE, nullptr);
  OVERLAPPED wait = {};
  wait.hEvent = moved;
  HANDLE address = nullptr;
  bool asked = false;
  for (;;) {
    // (Asked for before it is read: what changes between the two is not missed.)
    if (key) RegNotifyChangeKeyValue(key, TRUE, REG_NOTIFY_CHANGE_NAME | REG_NOTIFY_CHANGE_LAST_SET | REG_NOTIFY_THREAD_AGNOSTIC, changed, TRUE);
    if (!asked) asked = NotifyAddrChange(&address, &wait) == ERROR_IO_PENDING;
    const auto round = [] {
      Lock lock(&g_lock);
      return g_round;
    };
    const int before = round();
    *answer = Now();
    if (*answer != last) break;
    bool looks;
    {
      Lock lock(&g_lock);
      looks = g_looks;
    }
    if (round() != before) continue;  // (it was done just now)
    const HANDLE all[] = {changed, moved, g_done};
    const DWORD what = WaitForMultipleObjects(looks ? 3 : 2, all, FALSE, INFINITE);
    if (what == WAIT_FAILED) break;
    if (what == WAIT_OBJECT_0 + 1) {  // another network, which may have a script of its own
      ResetEvent(moved);
      asked = false;
      Sleep(1000);  // (its servers for names come a moment later)
      Lock lock(&g_lock);
      g_looked = false;
    }
  }
  if (asked) {
    CancelIPChangeNotify(&wait);
    WaitForSingleObject(moved, 1000);
  }
  CloseHandle(moved);
  if (key) RegCloseKey(key);  // (which also ends the question about its changes)
  CloseHandle(changed);
  return 0;
}

// What a script says of an address, as scripts say it: "DIRECT" or "PROXY host:port; PROXY host:port".
int64_t ProxyFor(const std::string& script, const std::string& url, std::string* answer) {
  *answer = "DIRECT";
  if (!Session()) return 0;
  const std::wstring where = Wide(script), what = Wide(url);
  WINHTTP_AUTOPROXY_OPTIONS how = {};
  how.dwFlags = WINHTTP_AUTOPROXY_CONFIG_URL;
  how.lpszAutoConfigUrl = where.c_str();
  how.fAutoLogonIfChallenged = TRUE;
  WINHTTP_PROXY_INFO is = {};
  if (!WinHttpGetProxyForUrl(Session(), what.c_str(), &how, &is)) {
    // (As browsers do: a script that cannot be had is none.)
    Log("the script of the proxy does not answer: error %lu", GetLastError());
    return 0;
  }
  std::string out;
  if (is.dwAccessType == WINHTTP_ACCESS_TYPE_NAMED_PROXY) {
    for (const std::string& one : Split(Utf8(is.lpszProxy), "; ")) {
      Server server;
      const size_t kind = one.find('=');
      if (!Read(kind == std::string::npos ? one : one.substr(kind + 1), &server)) continue;
      Name(server);
      const bool six = server.host.find(':') != std::string::npos;
      out += (out.empty() ? "PROXY " : "; PROXY ") + (six ? "[" + server.host + "]" : server.host) + ":" + std::to_string(server.port);
    }
  }
  for (wchar_t* one : {is.lpszProxy, is.lpszProxyBypass}) if (one) GlobalFree(one);
  if (!out.empty()) *answer = out;
  return 0;
}

// Windows keeps boxes from servers of this computer, also from a proxy that its own settings name.  The process outside
// connects to that one, and to nothing else here, and gives the connection to the box.
uint64_t ProxyHere(int port, const std::string& kind) {
  const bool six = kind != "4";
  {
    Lock lock(&g_lock);
    if (!g_here.count(port)) return INVALID_SOCKET;
  }
  WSADATA data;
  static const int started = WSAStartup(MAKEWORD(2, 2), &data);
  if (started != 0) return INVALID_SOCKET;
  const SOCKET s = WSASocketW(six ? AF_INET6 : AF_INET, SOCK_STREAM, IPPROTO_TCP, nullptr, 0, WSA_FLAG_OVERLAPPED | WSA_FLAG_NO_HANDLE_INHERIT);
  if (s == INVALID_SOCKET) return s;
  sockaddr_in four = {};
  four.sin_family = AF_INET;
  four.sin_port = htons(static_cast<uint16_t>(port));
  four.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
  sockaddr_in6 long_one = {};
  long_one.sin6_family = AF_INET6;
  long_one.sin6_port = four.sin_port;
  long_one.sin6_addr = in6addr_loopback;
  if (kind == "46") {  // ::ffff:127.0.0.1
    const uint8_t mapped[16] = {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0xff, 0xff, 127, 0, 0, 1};
    memcpy(&long_one.sin6_addr, mapped, sizeof mapped);
    DWORD no = 0;
    setsockopt(s, IPPROTO_IPV6, IPV6_V6ONLY, reinterpret_cast<char*>(&no), sizeof no);
  }
  if (connect(s, six ? reinterpret_cast<sockaddr*>(&long_one) : reinterpret_cast<sockaddr*>(&four), six ? sizeof long_one : sizeof four) == 0) return s;
  const int error = WSAGetLastError();
  closesocket(s);
  WSASetLastError(error);
  return INVALID_SOCKET;
}

// In a box: whether this port is one of those, from what was answered there.
void ProxyHeard(const std::string& answer) {
  if (answer.compare(0, 7, "server\t") == 0) {
    const std::vector<std::string> words = Split(answer, "\t");
    if (words.size() >= 3) Name({words[1], atoi(words[2].c_str())});
    return;
  }
  for (const std::string& one : Split(answer, ";")) {
    const size_t at = one.find("PROXY ");
    Server server;
    if (at != std::string::npos && Read(one.substr(at + 6), &server)) Name(server);
  }
}
bool ProxyIsHere(int port) {
  Lock lock(&g_lock);
  return g_here.count(port) != 0;
}
