// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// Is anybody there?  A socket of ICMP, as "ping" and Java's isReachable have.
#include <arpa/inet.h>
#include <errno.h>
#include <netinet/icmp6.h>
#include <netinet/in.h>
#include <netinet/ip_icmp.h>
#include <poll.h>
#include <stdio.h>
#include <string.h>
#include <sys/socket.h>
#include <unistd.h>

static void Ping(int family) {
  const int s = socket(family, SOCK_DGRAM, family == AF_INET ? IPPROTO_ICMP : IPPROTO_ICMPV6);
  if (s < 0) { printf("no socket: %s\n", strerror(errno)); return; }
  struct sockaddr_storage to = {}, from = {}, own = {};
  struct sockaddr_in* four = (void*)&to;
  struct sockaddr_in6* six = (void*)&to;
  to.ss_family = family;
  if (family == AF_INET) four->sin_addr.s_addr = htonl(INADDR_LOOPBACK);
  else six->sin6_addr = in6addr_loopback;
  const socklen_t size = family == AF_INET ? sizeof *four : sizeof *six;

  unsigned char ask[8 + 56] = {}, answer[200];
  ask[0] = family == AF_INET ? ICMP_ECHO : ICMP6_ECHO_REQUEST;
  for (int i = 0; i < 56; i++) ask[8 + i] = i * 3;
  struct pollfd p = {s, POLLIN, 0};
  printf("nothing yet: %d\n", poll(&p, 1, 50));
  for (int n = 1; n <= 3; n++) {
    ask[7] = n;
    printf("send %zd\n", sendto(s, ask, sizeof ask, 0, (void*)&to, size));
    printf("poll %d\n", poll(&p, 1, 5000));
    socklen_t length = sizeof from;
    const ssize_t got = recvfrom(s, answer, sizeof answer, 0, (void*)&from, &length);
    char text[64] = "";
    if (family == AF_INET) inet_ntop(family, &((struct sockaddr_in*)&from)->sin_addr, text, sizeof text);
    else inet_ntop(family, &((struct sockaddr_in6*)&from)->sin6_addr, text, sizeof text);
    printf("%zd from %s: type %d, code %d, number %d, the same data %d\n", got, text, answer[0], answer[1],
           answer[6] << 8 | answer[7], got == sizeof ask && memcmp(ask + 8, answer + 8, 56) == 0);
    length = sizeof own;
    getsockname(s, (void*)&own, &length);
    const int port = ntohs(family == AF_INET ? ((struct sockaddr_in*)&own)->sin_port : ((struct sockaddr_in6*)&own)->sin6_port);
    printf("it is ours: %d\n", port != 0 && (answer[4] << 8 | answer[5]) == port);
    if (family == AF_INET) {
      unsigned sum = 0;
      for (int i = 0; i < got; i += 2) sum += answer[i] << 8 | answer[i + 1];
      while (sum >> 16) sum = (sum & 0xFFFF) + (sum >> 16);
      printf("the sum is right: %d\n", sum == 0xFFFF);
    }
  }
  ask[0] = 13;  // another kind of message
  printf("another kind: %zd %s\n", sendto(s, ask, sizeof ask, 0, (void*)&to, size), strerror(errno));
  errno = 0;
  printf("a short one: %zd %s\n", sendto(s, ask, 4, 0, (void*)&to, size), strerror(errno));
  close(s);
}

int main(void) {
  Ping(AF_INET);
  Ping(AF_INET6);
  return 0;
}
