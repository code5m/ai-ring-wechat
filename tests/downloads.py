#!/usr/bin/env python3
"""Real local TLS transfers, never production-source or WeChat proof."""
import collections
import hashlib
import http.server
import json
import os
import pathlib
import ssl
import subprocess
import tempfile
import threading
from smoke import bundle, sha

COMMANDS = [["bash", "shell/ai-ring.sh"], ["java", "-jar", "java/target/ai-ring-workflow-0.2.0.jar"], ["rust/target/debug/ai-ring-wechat"]]

with tempfile.TemporaryDirectory(prefix="ai-ring-downloads-") as directory:
    root = pathlib.Path(directory)
    archive = root / "fixture_FULL.zip"
    bundle(archive, "下载校验")
    payload = archive.read_bytes()
    counts = collections.Counter()
    class Handler(http.server.BaseHTTPRequestHandler):
        def log_message(self, *args):
            pass
        def do_GET(self):
            route = self.path.split("?")[0]
            counts[route] += 1
            self.send_response({"/redirect": 302, "/denied": 403}.get(route, 200))
            if route == "/redirect":
                self.send_header("Location", "/ok")
            data = b"not a zip" if route == "/invalid" else payload
            length = len(data) + 100 if route == "/truncated" else len(data)
            if route == "/oversize":
                length = 33554433
            self.send_header("Content-Length", str(length))
            self.end_headers()
            if route not in ("/redirect", "/denied", "/oversize"):
                self.wfile.write(data)

    ca = root / "ca.pem"
    key = root / "key.pem"
    ca_key = root / "ca-key.pem"
    cert = root / "server.pem"
    csr = root / "server.csr"
    extensions = root / "extensions.cnf"
    extensions.write_text("subjectAltName=DNS:localhost,IP:127.0.0.1\nbasicConstraints=critical,CA:FALSE\nkeyUsage=critical,digitalSignature,keyEncipherment\nextendedKeyUsage=serverAuth\n")
    subprocess.run(["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "1", "-keyout", str(ca_key), "-out", str(ca), "-subj", "/CN=Local test CA"], check=True, capture_output=True)
    subprocess.run(["openssl", "req", "-new", "-newkey", "rsa:2048", "-nodes", "-keyout", str(key), "-out", str(csr), "-subj", "/CN=localhost"], check=True, capture_output=True)
    subprocess.run(["openssl", "x509", "-req", "-in", str(csr), "-CA", str(ca), "-CAkey", str(ca_key), "-CAcreateserial", "-days", "1", "-out", str(cert), "-extfile", str(extensions)], check=True, capture_output=True)
    server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.load_cert_chain(cert, key)
    server.socket = context.wrap_socket(server.socket, server_side=True)
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    base = f"https://localhost:{server.server_port}"
    environment = dict(os.environ, AIRING_CA_FILE=str(ca), NO_PROXY="localhost,127.0.0.1", no_proxy="localhost,127.0.0.1")
    def call(command, *args, ok=True, trusted=True):
        env = environment.copy()
        if not trusted:
            env.pop("AIRING_CA_FILE", None)
        result = subprocess.run(command + list(map(str, args)), capture_output=True, text=True, env=env, timeout=75)
        assert (result.returncode == 0) == ok, (command, args, result.returncode, result.stdout, result.stderr)
        assert "private-signed-marker" not in result.stdout + result.stderr
        return result.stdout.strip()
    try:
        for i, command in enumerate(COMMANDS):
            request = root / "request.json"
            url = base + "/ok?signature=private-signed-marker"
            request.write_text(json.dumps({"url": url, "sha256": sha(archive)}))
            source = f"download-{i}"
            version = pathlib.Path(call(command, "download", root, source, request))
            assert (version / "archive.zip").read_bytes() == payload
            receipt_path = version.parent / "downloads" / (sha(archive) + ".json")
            receipt = json.loads(receipt_path.read_text())
            assert receipt["url_sha256"] == hashlib.sha256(url.encode()).hexdigest()
            assert receipt["sha256"] == sha(archive) and receipt["bytes"] == len(payload)
            assert receipt["parent"] == "-" and receipt["state"] == "downloaded"
            assert "private-signed-marker" not in receipt_path.read_text()
            total = sum(counts.values())
            for reader in COMMANDS:
                call(reader, "verify", root, source, sha(archive))
                assert pathlib.Path(call(reader, "download", root, source, request)) == version
            assert sum(counts.values()) == total, "idempotent receipt must avoid a second network transfer"
            for route in ("redirect", "denied", "oversize", "truncated", "invalid", "wrong-hash", "untrusted"):
                url = base + ("/ok" if route in ("wrong-hash", "untrusted") else "/" + route) + "?signature=private-signed-marker"
                expected = "0" * 64 if route == "wrong-hash" else hashlib.sha256(b"not a zip").hexdigest() if route == "invalid" else sha(archive)
                request.write_text(json.dumps({"url": url, "sha256": expected}))
                failed_source = f"bad-{i}-{route}"
                call(command, "download", root, failed_source, request, ok=False, trusted=route != "untrusted")
                folder = root / "01_原包" / failed_source
                assert not (folder / expected).exists()
                assert not list(folder.glob(".download-*")) and not (folder / ".lock").exists()
                assert not list((folder / "downloads").glob("*.json"))
            for invalid_url in ("http://localhost/test", base + "/ok#fragment", "https://user:pass@localhost/test"):
                request.write_text(json.dumps({"url": invalid_url, "sha256": sha(archive)}))
                call(command, "download", root, f"invalid-url-{i}", request, ok=False)
        assert counts["/ok"] == 6, counts  # one valid + one wrong-hash per language; no redirects or duplicate GETs
        print("PASS: Java/Rust/Shell TLS downloads, receipt interoperability, no duplicate GET, redirect/status/size/truncation/hash/ZIP/TLS rejection and cleanup. Local fixture only.")
    finally:
        server.shutdown()
        server.server_close()
        thread.join()
