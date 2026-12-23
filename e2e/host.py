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
Port 8097/udp echoes datagrams.
"""
import base64
import io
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

    def do_GET(self):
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
