# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
"""Stands between an app of mail and its server, and sends a letter at an exact moment:  mail_between.py <port> <port of the server> <port for sending>

An app that waits for letters looks for them first, opens the folder on another connection ("EXAMINE INBOX") and says "IDLE" there.
What happens to a letter that comes between the first and the second?  With a file between.txt ("<n> <subject>") a letter with that
subject is sent when the n-th opening of the folder since then is asked for, and only when the server has it the opening goes on.
between_log.txt has every opening, every "IDLE" and the letter, in their order: "<connection> <what>".
"""
import os
import re
import smtplib
import socket
import sys
import threading
from email.message import EmailMessage

PORT, SERVER, SENDING = map(int, sys.argv[1:4])
lock = threading.Lock()
opened = 0
wanted = None  # what between.txt said: another word begins another count


def tell(text):
    with open("between_log.txt", "a", encoding="utf-8") as log:
        print(text, file=log, flush=True)


def send(subject):
    letter = EmailMessage()
    letter["From"], letter["To"], letter["Subject"] = "ron@mail.test", "dana@mail.test", subject
    letter.set_content("נתראה מחר בבוקר")
    with smtplib.SMTP("127.0.0.1", SENDING, timeout=30) as server:
        server.send_message(letter)


def opens(number):
    """The folder is opened: whether the letter comes now."""
    global opened, wanted
    with lock:
        if not os.path.exists("between.txt"):
            opened, wanted = 0, None
        else:
            with open("between.txt", encoding="utf-8") as file:
                said = file.read().strip()
            opened = opened + 1 if said == wanted else 1
            wanted = said
            at, subject = said.split(" ", 1)
            if opened == int(at):
                send(subject)
                tell(f"{number} letter")
        tell(f"{number} open")


def answers(server, app):
    try:
        while data := server.recv(65536):
            app.sendall(data)
    except OSError:
        pass
    for one in (app, server):
        try:
            one.shutdown(socket.SHUT_RDWR)
        except OSError:
            pass


def serve(app, number):
    try:
        server = socket.create_connection(("127.0.0.1", SERVER), 30)
        server.settimeout(None)
        threading.Thread(target=answers, args=(server, app), daemon=True).start()
        for line in app.makefile("rb"):
            if re.match(rb'\S+ (EXAMINE|SELECT) "?INBOX"?\s*$', line, re.I):
                opens(number)
            elif re.match(rb"\S+ IDLE\s*$", line, re.I):
                tell(f"{number} idle")
            server.sendall(line)
        server.shutdown(socket.SHUT_RDWR)
    except OSError:
        pass
    finally:
        app.close()


listener = socket.create_server(("127.0.0.1", PORT))
print("ready", flush=True)
number = 0
while True:
    app, _ = listener.accept()
    number += 1
    threading.Thread(target=serve, args=(app, number), daemon=True).start()
