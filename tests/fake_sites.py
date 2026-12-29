#!/usr/bin/env python3
# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# The sites of tests/webstate.ps1, all on this computer and by https: login.test, where a person says who they are;
# bank.test, which has an app; and shady.test, of which an app says so, and the site does not.
#   fake_sites.py <certificate> <key> <the list of bank.test, once it is there> <where to write what pages say>
import http.server, os, ssl, sys, threading, urllib.parse

cert, key, links, told = sys.argv[1:]
lock = threading.Lock()
HEAD = '<!doctype html><meta charset=utf-8><meta name=viewport content="width=device-width"><script>const say=w=>fetch("https://login.test/said?"+encodeURIComponent(w),{mode:"no-cors",keepalive:true});</script>'
KEEP = HEAD + '''<h1>keep</h1><script>
const n = new URLSearchParams(location.search).get('n');
const cookie = (document.cookie.match(/kept=(\\d+)/) || [0, 0])[1], local = localStorage.kept || 0;
const base = indexedDB.open('kept', 1);
base.onupgradeneeded = () => base.result.createObjectStore('all');
base.onerror = () => say('no database ' + base.error);
base.onsuccess = () => {
  const work = base.result.transaction('all', 'readwrite'), all = work.objectStore('all'), had = all.get('n');
  had.onsuccess = () => all.put(n, 'n');
  work.oncomplete = async () => {
    document.cookie = 'kept=' + n + '; max-age=864000; secure';
    localStorage.kept = n;
    await say('kept ' + n + ' had ' + cookie + ' ' + local + ' ' + (had.result || 0));
  };
};
</script>'''
PARTS = HEAD + '''<h1>parts</h1><script>
onmessage = e => { if (e.origin === location.origin) say('window ' + e.data); };
setTimeout(() => { if (!open('/other')) say('window none'); say('cookies ' + own.ask('https://bank.test/who')); }, 500);
</script>'''

class Site(http.server.BaseHTTPRequestHandler):
    protocol_version = 'HTTP/1.1'
    def log_message(self, *words): pass
    def tell(self, line):
        with lock, open(told, 'a', encoding='utf-8') as out: out.write(line + '\n')
    def give(self, text, type='text/html; charset=utf-8', code=200, **more):
        body = text.encode()
        self.send_response(code)
        for name, value in {'Content-Type': type, 'Content-Length': str(len(body)), 'Cache-Control': 'no-store', **more}.items(): self.send_header(name.replace('_', '-'), value)
        self.end_headers(); self.wfile.write(body)
    def do_GET(self):
        host, at = self.headers.get('Host', ''), urllib.parse.urlsplit(self.path)
        to = urllib.parse.parse_qs(at.query).get('to', [''])[0]
        if at.path == '/.well-known/assetlinks.json':
            self.tell(f'asked {host}')
            if host == 'bank.test' and os.path.exists(links): self.give(open(links, encoding='utf-8').read(), 'application/json')
            else: self.give('none', code=404)
        elif at.path == '/said':
            self.tell(urllib.parse.unquote(at.query)); self.give('ok')
        elif at.path == '/start':  # all of it is a link
            self.give(HEAD + f'<a style="position:fixed;inset:0;background:#2f74e8" href="/login?to={urllib.parse.quote(to, safe="")}">.</a><script>onload=()=>say("start "+innerWidth)</script>')
        elif at.path == '/login': self.give('', code=302, Location=to)
        elif at.path == '/keep': self.give(KEEP)
        elif at.path == '/parts': self.give(PARTS, Set_Cookie='who=dana; Path=/; Secure; HttpOnly')
        elif at.path == '/other': self.give(HEAD + '<script>opener.postMessage("other", location.origin); close()</script>')
        elif at.path == '/who': self.give(self.headers.get('Cookie', 'nobody'), 'text/plain')
        else: self.give(HEAD + '<h1>a page</h1><script>say("page " + location.href)</script>')

server = http.server.ThreadingHTTPServer(('127.0.0.1', 443), Site)
context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER); context.load_cert_chain(cert, key)
# (The greeting is done in the thread of each connection: one that says nothing must not stop the others.)
server.socket = context.wrap_socket(server.socket, server_side=True, do_handshake_on_connect=False)
print('ready', flush=True)
server.serve_forever()
