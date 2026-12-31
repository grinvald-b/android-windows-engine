#!/usr/bin/env python3
# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# Google's servers of messages, as far as a phone sees them, all on this computer: where a phone gets its number, where an
# app gets its address, and the one connection on which all messages come (MCS, port 5228).  So tests/push.ps1 goes the
# whole way of a message, and it can stop each part.
#   fake_push.py <certificate> <key> <messages to send> <where to write what came>
# A message is a line: <number> <app> <seconds that it is good for> <what replaces it, or ->.
import gzip, hashlib, http.server, json, os, socket, socketserver, ssl, struct, sys, threading, time, urllib.parse

cert, key, sends, told = sys.argv[1:]
lock = threading.Lock()
def tell(line):
    with lock, open(told, 'a', encoding='utf-8') as out: out.write(line + '\n')

# ---- protobuf
def varint(n):
    out = b''
    while n > 127: out += bytes([n & 127 | 128]); n >>= 7
    return out + bytes([n])
def field(number, value):
    if isinstance(value, int): return varint(number << 3) + varint(value)
    if isinstance(value, str): value = value.encode()
    return varint(number << 3 | 2) + varint(len(value)) + value
def fields(data):
    at = 0
    def number():
        nonlocal at
        n = shift = 0
        while True:
            b = data[at]; at += 1; n |= (b & 127) << shift; shift += 7
            if b < 128: return n
    while at < len(data):
        tag = number(); kind = tag & 7
        if kind == 0: value = number()
        elif kind == 1: value = data[at:at + 8]; at += 8
        elif kind == 5: value = data[at:at + 4]; at += 4
        elif kind == 2: n = number(); value = data[at:at + n]; at += n
        else: raise ValueError(f'kind {kind}')
        yield tag >> 3, value

# ---- the sites
class Site(http.server.BaseHTTPRequestHandler):
    protocol_version = 'HTTP/1.1'
    def log_message(self, *words): pass
    def body(self):
        if self.headers.get('Transfer-Encoding', '').lower() == 'chunked':
            all = b''
            while n := int(self.rfile.readline().split(b';')[0], 16): all += self.rfile.read(n); self.rfile.readline()
            self.rfile.readline(); return all
        return self.rfile.read(int(self.headers.get('Content-Length', 0)))
    def give(self, body, type, code=200, **more):
        self.send_response(code)
        for name, value in {'Content-Type': type, 'Content-Length': str(len(body)), **more}.items(): self.send_header(name.replace('_', '-'), value)
        self.end_headers(); self.wfile.write(body)
    def do_POST(self):
        host, body = self.headers.get('Host', ''), self.body()
        if self.path == '/checkin':
            tell('checkin')
            answer = field(1, 1) + field(3, int(time.time() * 1000)) + varint(7 << 3 | 1) + struct.pack('<Q', 4242424242) + varint(8 << 3 | 1) + struct.pack('<Q', 1717171717) + field(11, 'test')
            self.give(gzip.compress(answer), 'application/x-protobuffer', Content_Encoding='gzip')
        elif self.path == '/c2dm/register3':
            form = {k: v[0] for k, v in urllib.parse.parse_qs(body.decode()).items()}
            tell(f"register {form.get('app')} {form.get('sender')}")
            self.give(f"token={form.get('app')}:test".encode(), 'text/plain')
        elif self.path == '/auth':  # (tests/tokens.ps1: a token is for one app of one maker)
            form = {k: v[0] for k, v in urllib.parse.parse_qs(body.decode()).items()}
            app, sign = form.get('app', '-'), form.get('client_sig', '-')
            good = form.get('Token') == 'the-word-of-nobody' and form.get('Email') == 'nobody@example.com'
            tell(f"auth {app} {sign} {'good' if good else 'bad'}")
            token = 'token-' + hashlib.sha1(f"{app} {sign} {form.get('service')}".encode()).hexdigest()
            if good: self.give(f'Auth={token}\nissueAdvice=auto\nExpiry={int(time.time()) + 3600}\n'.encode(), 'text/plain')
            else: self.give(b'Error=BadAuthentication\n', 'text/plain', 403)
        elif host.startswith('firebaseinstallations.'):
            if self.headers.get('Content-Encoding') == 'gzip': body = gzip.decompress(body)
            asked = json.loads(body or b'{}'); token = {'token': 'a.b.c', 'expiresIn': '604800s'}
            tell('installation')
            self.give(json.dumps(token if self.path.endswith('authTokens:generate') else {'name': 'x', 'fid': asked.get('fid', 'c0000000000000000000ab'), 'refreshToken': 'r', 'authToken': token}).encode(), 'application/json')
        else:
            tell(f'nothing for {host}{self.path}'); self.give(b'none', 'text/plain', 404)
    def do_GET(self):
        tell(f'nothing for {self.headers.get("Host", "")}{self.path}'); self.give(b'none', 'text/plain', 404)

# ---- the connection
PING, ACK, LOGIN, WELCOME, CLOSE, IQ, MESSAGE = 0, 1, 2, 3, 4, 7, 8
class Line(socketserver.BaseRequestHandler):
    def read(self, n):
        out = b''
        while len(out) < n:
            more = self.request.recv(n - len(out))
            if not more: raise EOFError
            out += more
        return out
    def part(self):
        tag = self.read(1)[0]; n = shift = 0
        while True:
            b = self.read(1)[0]; n |= (b & 127) << shift; shift += 7
            if b < 128: return tag, self.read(n)
    def send(self, tag, data):
        with self.lock: self.request.sendall(bytes([tag]) + varint(len(data)) + data)
    def handle(self):
        self.lock = threading.Lock(); self.open = True
        try:
            self.request.do_handshake()
            self.read(1)  # (which form of all this)
            tag, data = self.part()
            # Clients may repeat received_persistent_id or join IDs in one field.
            # Our mock issues decimal IDs, so "|" is never part of an ID.
            had = {item for n, value in fields(data) if n == 10
                   for item in value.decode('utf-8').split('|') if item}
            tell(f'login had {" ".join(sorted(had)) or "-"}')
            self.request.sendall(bytes([41]))
            self.send(WELCOME, field(1, 'x') + field(8, int(time.time() * 1000)))
            threading.Thread(target=self.sends, args=(had,), daemon=True).start()
            while True:
                tag, data = self.part()
                if tag == PING: tell('ping'); self.send(ACK, b'')
                elif tag == CLOSE: break
        except (EOFError, OSError) as e: tell(f'gone {type(e).__name__}')
        finally: self.open = False
    def sends(self, had):
        while self.open:
            for line in open(sends, encoding='utf-8').read().split('\n') if os.path.exists(sends) else []:
                if len(line.split()) != 4: continue
                n, app, lasts, instead = line.split()
                if n in had: continue
                had.add(n)
                try:
                    self.send(MESSAGE, field(2, n) + field(3, '123456789012') + field(5, app) + (field(6, instead) if instead != '-' else b'')
                              + field(7, field(1, 'n') + field(2, n)) + field(9, n) + field(17, int(lasts)) + field(18, int(time.time() * 1000)))
                    tell(f'sent {n}')
                except OSError: return
            time.sleep(.2)

context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER); context.load_cert_chain(cert, key)
class Lines(socketserver.ThreadingTCPServer):
    allow_reuse_address = daemon_threads = True
    def get_request(self):
        s, who = super().get_request()
        return context.wrap_socket(s, server_side=True, do_handshake_on_connect=False), who
site = http.server.ThreadingHTTPServer(('127.0.0.1', 443), Site)
site.socket = context.wrap_socket(site.socket, server_side=True, do_handshake_on_connect=False)
threading.Thread(target=Lines(('127.0.0.1', 5228), Line).serve_forever, daemon=True).start()
print('ready', flush=True)
site.serve_forever()
