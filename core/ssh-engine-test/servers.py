#!/usr/bin/env python3
"""Helper servers for the SSH engine integration test (CI only).

  127.0.0.1:18080  HTTP: /small, /big (20 MiB, byte i = i % 251)
  127.0.0.1:19999  UDP echo
  127.0.0.1:18092  black hole: a listener whose accept queue is full, so new SYNs are dropped and a
                   connect hangs (a destination the SSH server cannot reach in time)
  127.0.0.1:18880  payload proxy: CONNECT host:port -> 200 + relay; GET with Upgrade -> 101 + relay
                   to sshd 2299; any other request -> 200 OK and wait for the next request block
  127.0.0.1:18443  TLS (self-signed) -> relay to 18880   (TLS then payload)
  127.0.0.1:18444  TLS (self-signed) -> relay to 2299    (stunnel style)
Every request block and TLS server name is appended to <dir>/proxy.log.
"""
import json
import os
import socket
import ssl
import sys
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

DIR = sys.argv[1]
LOG = os.path.join(DIR, "proxy.log")
LOCK = threading.Lock()
BIG = bytes(i % 251 for i in range(251)) * (20 * 1024 * 1024 // 251 + 1)
BIG = BIG[: 20 * 1024 * 1024]


def log(kind, **kw):
    with LOCK, open(LOG, "a") as f:
        f.write(json.dumps({"kind": kind, **kw}) + "\n")


class Http(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.0"

    def do_GET(self):
        body = b"tim3-ssh-ok\n" if self.path == "/small" else BIG if self.path == "/big" else None
        if body is None:
            self.send_response(404)
            self.end_headers()
            return
        self.send_response(200)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, *a):
        pass


def pipe(a, b):
    try:
        while True:
            d = a.recv(65536)
            if not d:
                break
            b.sendall(d)
    except OSError:
        pass
    finally:
        for s in (a, b):
            try:
                s.shutdown(socket.SHUT_RDWR)
            except OSError:
                pass


def relay(client, target):
    up = socket.create_connection(target)
    threading.Thread(target=pipe, args=(client, up), daemon=True).start()
    pipe(up, client)


def read_block(conn):
    data = b""
    while b"\r\n\r\n" not in data:
        d = conn.recv(1)
        if not d:
            return None
        data += d
    return data.decode("latin-1")


def proxy_conn(conn):
    try:
        while True:
            block = read_block(conn)
            if block is None:
                return
            first = block.split("\r\n", 1)[0]
            log("block", text=block)
            if first.upper().startswith("CONNECT "):
                hp = first.split(" ")[1]
                host, port = hp.rsplit(":", 1)
                conn.sendall(b"HTTP/1.1 200 Connection established\r\n\r\n")
                relay(conn, (host.strip("[]"), int(port)))
                return
            if "upgrade: websocket" in block.lower():
                conn.sendall(b"HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n\r\n")
                relay(conn, ("127.0.0.1", 2299))
                return
            conn.sendall(b"HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n")
    except OSError:
        pass
    finally:
        conn.close()


def serve_tcp(port, handler):
    srv = socket.socket()
    srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    srv.bind(("127.0.0.1", port))
    srv.listen(64)
    while True:
        c, _ = srv.accept()
        threading.Thread(target=handler, args=(c,), daemon=True).start()


def tls_context():
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.load_cert_chain(os.path.join(DIR, "tls.crt"), os.path.join(DIR, "tls.key"))

    def sni(sock, name, c):
        log("sni", name=name)

    ctx.sni_callback = sni
    return ctx


def serve_tls(port, target):
    ctx = tls_context()

    def handle(c):
        try:
            s = ctx.wrap_socket(c, server_side=True)
            relay(s, target)
        except (OSError, ssl.SSLError) as e:
            log("tls_error", port=port, error=str(e))

    serve_tcp(port, handle)


def udp_echo():
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    s.bind(("127.0.0.1", 19999))
    while True:
        d, a = s.recvfrom(65535)
        s.sendto(b"echo:" + d, a)


BLACK_HOLE = []


def black_hole(port):
    s = socket.socket()
    s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    s.bind(("127.0.0.1", port))
    s.listen(0)
    for _ in range(4):  # fill the accept queue; never accept
        c = socket.socket()
        c.setblocking(False)
        c.connect_ex(("127.0.0.1", port))
        BLACK_HOLE.append(c)
    BLACK_HOLE.append(s)


if __name__ == "__main__":
    threading.Thread(target=lambda: ThreadingHTTPServer(("127.0.0.1", 18080), Http).serve_forever(), daemon=True).start()
    threading.Thread(target=udp_echo, daemon=True).start()
    threading.Thread(target=serve_tcp, args=(18880, proxy_conn), daemon=True).start()
    threading.Thread(target=serve_tls, args=(18443, ("127.0.0.1", 18880)), daemon=True).start()
    threading.Thread(target=serve_tls, args=(18444, ("127.0.0.1", 2299)), daemon=True).start()
    black_hole(18092)
    print("servers ready", flush=True)
    threading.Event().wait()
