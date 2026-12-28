# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
"""Plugs and lamps that are not there, for the test of engine.devices: one of each kind at the
ports 8131 to 8134, and one at port 80 that is found by mDNS.  Prints what they hear.
At port 8135 is a page for engine.browser that wants to know where it is, and adds it to its address, and the
site of a bank that there is not, with a name and a picture for the home screen."""
import base64
import html
import json
import socket
import struct
import sys
import threading
import zlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, unquote, urlencode, urlsplit

if len(sys.argv) > 1:
    sys.stdout = open(sys.argv[1], "w", encoding="utf-8", buffering=1)


class Fake(BaseHTTPRequestHandler):
    def log_message(self, *words):
        pass

    def answer(self, value):
        data = value if isinstance(value, bytes) else value.encode() if isinstance(value, str) else json.dumps(value, ensure_ascii=False).encode()
        self.send_response(200 if value is not None else 404)
        if isinstance(value, str):
            self.send_header("Content-Type", "text/html; charset=utf-8")
        if isinstance(value, bytes):
            self.send_header("Content-Type", "image/png")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        self.do_POST()

    def do_POST(self):
        body = self.rfile.read(int(self.headers.get("Content-Length") or 0)).decode()
        print(self.headers["Host"], self.path, body, flush=True)
        path, query = urlsplit(self.path).path, parse_qs(urlsplit(self.path).query)
        if path == "/router" and self.headers.get("Authorization") != "Basic " + base64.b64encode(b"admin:1234").decode():
            self.send_response(401)
            self.send_header("WWW-Authenticate", 'Basic realm="router"')
            self.send_header("Content-Length", "0")
            self.end_headers()
            return
        if path == "/gov/yes":  # the person is who they say: back to the app that asked
            self.send_response(302)
            self.send_header("Location", query["back"][0] + "?" + urlencode({"code": "4321", "state": query["state"][0]}))
            self.send_header("Content-Length", "0")
            self.end_headers()
            return
        self.answer(self.server.kind(self.server.state, path, query, body))


def shelly1(s, path, query, body):
    if path == "/shelly":
        return {"type": "SHSW-1", "mac": s["mac"], "auth": False, "num_outputs": 1}
    if path == "/relay/0":
        s["on"] = query["turn"][0] == "on"
        return {"ison": s["on"]}
    return {"relays": [{"ison": s["on"]}]} if path == "/status" else None


def shelly2(s, path, query, body):
    if path == "/shelly":
        return {"name": "מנורת סלון", "id": "shellyplus2", "mac": s["mac"], "gen": 2, "app": "Plus2PM", "auth_en": False}
    if path in ("/rpc/Switch.Set", "/rpc/Light.Set"):
        s["on" + query["id"][0]] = query["on"][0] == "true"
        return {"was_on": True}
    if path == "/rpc/Shelly.GetStatus":
        return {"sys": {}, "switch:0": {"id": 0, "output": s.get("on0", False)}, "switch:1": {"id": 1, "output": s.get("on1", True)}}


def tasmota(s, path, query, body):
    if path != "/cm":
        return None
    words = unquote(query["cmnd"][0]).split()
    if words[0] == "Status":
        return {"Status": {"DeviceName": "שקע דוד"}, "StatusNET": {"Mac": "AA:BB:CC:00:00:09"}}
    if words[0].startswith("Power"):
        s["on"] = words[1] == "On"
    if words[0] == "Dimmer":
        s["dim"] = int(words[1])
    return {"POWER": "ON" if s["on"] else "OFF", "Dimmer": s.get("dim", 40)}


def wled(s, path, query, body):
    if path == "/json/info":
        return {"brand": "WLED", "name": "פס אורות", "mac": s["mac"], "leds": {"count": 30}}
    if path == "/json/state":
        if body:
            s.update(json.loads(body))
        return {"on": s["on"], "bri": s.get("bri", 128)}


def picture(size):
    """A white ring on green."""
    rows = b"".join(b"\0" + b"".join(b"\xff\xff\xff" if size * 0.2 < ((x - size / 2) ** 2 + (y - size / 2) ** 2) ** 0.5 < size * 0.33
                                     else b"\x0b\x7a\x4b" for x in range(size)) for y in range(size))
    parts = (b"IHDR", struct.pack(">IIBBBBB", size, size, 8, 2, 0, 0, 0)), (b"IDAT", zlib.compress(rows)), (b"IEND", b"")
    return b"\x89PNG\r\n\x1a\n" + b"".join(struct.pack(">I", len(d)) + k + d + struct.pack(">I", zlib.crc32(k + d)) for k, d in parts)


def place(s, path, query, body):
    if path == "/bank":
        return """<!DOCTYPE html><meta name="viewport" content="width=device-width"><title>כניסה לחשבון | בנק לדוגמה בע"מ</title>
<meta property="og:site_name" content="בנק לדוגמה"><link rel="apple-touch-icon" href="/bank.png"><h1 dir="rtl">בנק לדוגמה</h1>"""
    if path == "/router":  # only for who knows the name and the password
        return "<!DOCTYPE html><title>Router</title><h1>the router is open</h1>"
    if path == "/gov":  # who are you?  With "waits": the person says yes on the telephone, and the page only sees that; with "form" it is sent
        to = html.escape("/gov/yes?" + urlencode({k: query[k][0] for k in ("back", "state")}))
        return f"""<!DOCTYPE html><meta charset="utf-8"><meta name="viewport" content="width=device-width"><title>הזדהות לדוגמה{" בטופס" if "form" in query else ""}</title>
<body dir="rtl"><h1>הזדהות לדוגמה</h1>""" + (f"""<script>setTimeout(() => location = "{to}".replace(/&amp;/g, "&"), 3000)</script>""" if "waits" in query else
                                              f"""<form method="post" action="{to}"><button style="position:fixed;inset:30% 5% 5%;background:#0b7a4b;color:#fff;font-size:40px;border:0">אישור</button></form>""" if "form" in query else
                                              f"""<a href="{to}" style="position:fixed;inset:30% 5% 5%;background:#0b7a4b;color:#fff;font-size:40px;text-align:center">אישור</a>""")
    if path == "/gov/pass":
        return {"name": "ישראלה ישראלי"} if query.get("code") == ["4321"] else None
    if path == "/print":  # as an account statement opens
        return """<!DOCTYPE html><meta charset="utf-8"><title>דף חשבון</title><body dir="rtl" onload="setTimeout(() => print(), 1500)">
<h1>דף חשבון לדוגמה</h1><table border="1" width="100%">""" + "".join(f"<tr><td>{n}.12.2026<td>תנועה {n}<td>{n * 100}.00 ש\"ח" for n in range(1, 21)) + "</table>"
    if path == "/bank.png":
        return picture(180)
    return """<!DOCTYPE html><title>Where</title><script>
navigator.geolocation.getCurrentPosition(
  p => location.hash = 'at=' + p.coords.latitude.toFixed(3) + ',' + p.coords.longitude.toFixed(3),
  e => location.hash = 'no=' + e.code + encodeURIComponent(e.message), {timeout: 20000})</script>""" if path == "/place" else None


def serve(port, kind, mac):
    try:
        server = ThreadingHTTPServer(("0.0.0.0", port), Fake)
    except OSError as error:
        print("port", port, error, flush=True)
        return
    server.kind, server.state = kind, {"on": False, "mac": mac}
    threading.Thread(target=server.serve_forever).start()


for n, (port, kind) in enumerate(((8131, shelly1), (8132, shelly2), (8133, tasmota), (8134, wled), (80, shelly1), (8135, place))):
    serve(port, kind, f"AABBCC00000{n}")
ear = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
ear.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
ear.bind(("", 5353))
for address in {a[4][0] for a in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET)}:
    try:
        ear.setsockopt(socket.IPPROTO_IP, socket.IP_ADD_MEMBERSHIP, struct.pack("4s4s", socket.inet_aton("224.0.0.251"), socket.inet_aton(address)))
        print("listens at", address, flush=True)
    except OSError as error:
        print(address, error, flush=True)
# Whether this computer lets them hear anything: one question as a program for IPv4 asks, one as Android does.
for family, to in ((socket.AF_INET, "224.0.0.251"), (socket.AF_INET6, "::ffff:224.0.0.251")):
    try:
        with socket.socket(family, socket.SOCK_DGRAM) as mouth:
            if family == socket.AF_INET6:
                mouth.setsockopt(socket.IPPROTO_IPV6, socket.IPV6_V6ONLY, 0)
            mouth.sendto(b"trial by " + family.name.encode(), (to, 5353))
    except OSError as error:
        print("trial", family.name, error, flush=True)
while True:
    data, sender = ear.recvfrom(9000)
    if data.startswith(b"trial"):
        print(data.decode(), "is heard", flush=True)
    if b"_shelly" in data and sender[1] != 5353:
        print("mdns", sender[0], flush=True)
        ear.sendto(data[:2] + b"\x84\x00" + data[4:], sender)
