"""Helper service of the emulator tests (started by servers.sh, as root).

Port 8099 on every address of this machine:
  /ip               the address the request came from: 10.9.x.2 or 10.8.x.2
                    means it went through that VPN, anything else means direct
  /bytes?n=N        N bytes, for usage and speed tests
  /config/NAME      a client config written by servers.sh
  /block?port=P     drops everything sent to a VPN server port (server "dies")
  /unblock          lifts every block
  /restart?name=N   restarts an OpenVPN server
  /sub, /sub64, /sub.zip, /subset   subscription answers; /redirect -> /sub
  /updates/...      stands in for GitHub's releases: /api, /releases.atom and
                    /releases/download/TAG/FILE, which redirects to the file
  /updates?mode=M   what it does: "none" (nothing new, the default), "ok",
                    "bad" (the API refuses and downloads break off) or
                    "damaged" (a file that does not match its checksum)
Port 8097/udp echoes datagrams.
"""
import base64
import hashlib
import io
import json
import os
import signal
import socket
import subprocess
import sys
import threading
import zipfile
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse

DIR = sys.argv[1]
blocked = []

# The app version on offer: update.apk if there is one, else something to download.
UPDATE_VERSION = "1.0.1"
UPDATE_FILE = os.path.join(DIR, "update.apk")
UPDATE = open(UPDATE_FILE, "rb").read() if os.path.isfile(UPDATE_FILE) else os.urandom(3_000_000)
UPDATE_NOTES = """## Green Ping Client

### تغییرات نسخه ۱.۰.۱
- **آپدیت** از داخل برنامه

---

### Changes
- **Updates** from inside the app
"""
update_mode = "none"


def rule(op, port, direction):
    chain, side = {"in": ("INPUT", "--dport"), "out": ("OUTPUT", "--sport")}[direction]
    for proto in ("udp", "tcp"):
        subprocess.run(["iptables", op, chain, "-p", proto, side, str(port), "-j", "DROP"], check=False)


def config(name):
    for ext in ("", ".conf", ".ovpn"):
        path = os.path.join(DIR, "configs", os.path.basename(name) + ext)
        if os.path.isfile(path):
            return open(path, "rb").read()
    return None


def zipped(names):
    out = io.BytesIO()
    with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as z:
        for n in names:
            z.writestr(n + ".conf", config(n))
    return out.getvalue()


class Handler(BaseHTTPRequestHandler):
    def reply(self, body, code=200, **headers):
        self.send_response(code)
        for k, v in headers.items():
            self.send_header(k, v)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def updates(self, path):
        tag = "android-v" + UPDATE_VERSION
        apk = f"Green-Ping-Client-{UPDATE_VERSION}-x86_64.apk"
        here = "http://" + self.headers["Host"] + "/updates"
        if path == "/api" and update_mode == "bad":
            self.reply(b'{"message":"API rate limit exceeded"}', 403)
        elif path == "/api":
            files = [{"name": apk, "size": len(UPDATE)}, {"name": "SHA256SUMS.txt", "size": 100}]
            new = [{"tag_name": tag, "draft": False, "body": UPDATE_NOTES, "assets": files}]
            other = [{"tag_name": "windows-v9.0.0", "draft": False, "body": "", "assets": []}]
            self.reply(json.dumps(other + (new if update_mode != "none" else [])).encode())
        elif path == "/releases.atom":
            self.reply(f'<feed><entry><link href="{here}/releases/tag/{tag}"/></entry></feed>'.encode())
        elif path == f"/releases/download/{tag}/SHA256SUMS.txt":
            self.reply(f"{hashlib.sha256(UPDATE).hexdigest()}  {apk}\n".encode())
        elif path == f"/releases/download/{tag}/{apk}":
            self.reply(b"", 302, Location=f"{here}/file")
        elif path == "/file":
            start = int((self.headers["Range"] or "bytes=0-")[6:].rstrip("-"))
            body = UPDATE[start:]
            if update_mode == "damaged":
                body = bytes([body[0] ^ 1]) + body[1:]
            self.send_response(206 if start else 200)
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            # A network that drops: a third of the file, then nothing.
            self.wfile.write(body[: len(UPDATE) // 3 + 1] if update_mode == "bad" else body)
            self.close_connection = True
        else:
            self.reply(b"", 404)

    def do_GET(self):
        global update_mode
        u = urlparse(self.path)
        q = {k: v[0] for k, v in parse_qs(u.query).items()}
        if u.path == "/ip":
            self.reply(self.client_address[0].encode())
        elif u.path == "/bytes":
            self.reply(bytes(int(q["n"])))
        elif u.path.startswith("/config/"):
            body = config(u.path[8:])
            self.reply(body or b"", 200 if body else 404)
        elif u.path == "/block":
            for direction in ("in",) if "deaf" in q else ("in", "out"):
                rule("-I", q["port"], direction)
                blocked.append((q["port"], direction))
            self.reply(b"ok")
        elif u.path == "/unblock":
            while blocked:
                rule("-D", *blocked.pop())
            self.reply(b"ok")
        elif u.path == "/restart":
            # SIGHUP: OpenVPN closes every session and starts over.
            out = subprocess.run(["pgrep", "-f", q["name"] + ".server"], capture_output=True, text=True).stdout
            for pid in out.split():
                os.kill(int(pid), signal.SIGHUP)
            self.reply(b"ok")
        elif u.path == "/sub":
            self.reply(b"\n".join([config("wg"), config("awg1")]))
        elif u.path == "/sub64":
            self.reply(base64.b64encode(config("awg2")))
        elif u.path == "/sub.zip":
            self.reply(zipped(["wg", "awg1", "awg2"]))
        elif u.path == "/subset":
            self.reply(zipped(["awg1"]))
        elif u.path == "/updates":
            update_mode = q["mode"]
            self.reply(b"ok")
        elif u.path.startswith("/updates/"):
            self.updates(u.path[8:])
        elif u.path == "/redirect":
            self.reply(b"", 302, Location="/sub.zip")
        else:
            self.reply(b"", 404)

    def log_message(self, fmt, *args):
        print(self.client_address[0], fmt % args, flush=True)


def udp_echo():
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    s.bind(("0.0.0.0", 8097))
    while True:
        data, addr = s.recvfrom(2048)
        s.sendto(data, addr)


threading.Thread(target=udp_echo, daemon=True).start()
ThreadingHTTPServer(("0.0.0.0", 8099), Handler).serve_forever()
