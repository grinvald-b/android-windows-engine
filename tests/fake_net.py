# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
"""A podcast that there is not, at port 8140 of this computer, for the test of real apps: a feed with two
episodes of a minute each.  Prints what is asked for.
fake_net.py --music <folder>   only writes the two sounds there."""
import io
import math
import os
import struct
import sys
import wave
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

if len(sys.argv) == 2:
    sys.stdout = open(sys.argv[1], "w", encoding="utf-8", buffering=1)


def tone(hertz, seconds=60, rate=22050):
    out = io.BytesIO()
    with wave.open(out, "wb") as w:
        w.setparams((1, 2, rate, 0, "NONE", ""))
        w.writeframes(b"".join(struct.pack("<h", int(9000 * math.sin(i * hertz * 2 * math.pi / rate))) for i in range(seconds * rate)))
    return out.getvalue()


SOUNDS = {"/1.wav": tone(330), "/2.wav": tone(440)}
if sys.argv[1:2] == ["--music"]:
    for name, sound in zip(("one.wav", "two.wav"), SOUNDS.values()):
        with open(os.path.join(sys.argv[2], name), "wb") as out:
            out.write(sound)
    sys.exit()
HERE = "http://localhost:8140"
FEED = ('<?xml version="1.0" encoding="UTF-8"?><rss version="2.0" xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd">'
        "<channel><title>הסכת לבדיקה</title><link>" + HERE + "/</link><description>שני פרקים</description><language>he</language>"
        + "".join(f"<item><title>פרק {n}</title><guid>fake-{n}</guid><description>דקה של צליל</description>"
                  f"<pubDate>Mon, 0{n} Dec 2026 10:00:00 +0000</pubDate><itunes:duration>60</itunes:duration>"
                  f'<enclosure url="{HERE}/{n}.wav" length="{len(SOUNDS[f"/{n}.wav"])}" type="audio/x-wav"/></item>' for n in (1, 2))
        + "</channel></rss>").encode()


class Podcast(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *words):
        pass

    def do_HEAD(self):
        self.do_GET()

    def do_GET(self):
        data, kind = (FEED, "application/rss+xml; charset=utf-8") if self.path == "/feed.xml" else (SOUNDS.get(self.path), "audio/x-wav")
        if data is None:
            self.send_response(404)
            self.send_header("Content-Length", "0")
            self.end_headers()
            return
        first, last, wanted = 0, len(data) - 1, self.headers.get("Range", "")
        if wanted.startswith("bytes="):
            start, _, end = wanted[6:].partition("-")
            first, last = int(start or 0), min(int(end or last), last)
        print(self.command, self.path, first, flush=True)
        self.send_response(206 if wanted else 200)
        self.send_header("Content-Type", kind)
        self.send_header("Accept-Ranges", "bytes")
        self.send_header("Content-Length", str(last - first + 1))
        if wanted:
            self.send_header("Content-Range", f"bytes {first}-{last}/{len(data)}")
        self.end_headers()
        if self.command == "GET":
            self.wfile.write(data[first:last + 1])


ThreadingHTTPServer(("127.0.0.1", 8140), Podcast).serve_forever()
