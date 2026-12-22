#!/usr/bin/env python3
"""Tests of how the MCP program connects: no redirects, and the server's own certificate by MAARSE_MCP_CA_FILE.

    python tools/maarse-mcp/maarse_mcp_test.py

The certificate test needs the `openssl` program (Git for Windows has one) and is skipped without it.
"""
import os
import shutil
import ssl
import subprocess
import tempfile
import threading
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

import maarse_mcp as mcp


def serve(handler, context=None):
    server = ThreadingHTTPServer(("127.0.0.1", 0), handler)
    server.handle_error = lambda *a: None
    if context:
        server.socket = context.wrap_socket(server.socket, server_side=True)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    return server


def answering(status, headers, seen):
    class Handler(BaseHTTPRequestHandler):
        def do_GET(self):
            seen.append(self.headers.get("Authorization"))
            self.send_response(status)
            for name, value in headers.items():
                self.send_header(name, value)
            self.end_headers()
            self.wfile.write(b'{"ok": true}')

        def log_message(self, *a):
            pass

    return Handler


class Connections(unittest.TestCase):
    def setUp(self):
        os.environ["MAARSE_MCP_TOKEN"] = "a-test-token"
        os.environ.pop("MAARSE_MCP_CA_FILE", None)
        os.environ.pop("MAARSE_MCP_SSH", None)

    def test_a_redirect_is_refused_and_the_token_goes_nowhere_else(self):
        elsewhere, asked = [], []
        other = serve(answering(200, {}, elsewhere))
        first = serve(answering(302, {"Location": f"http://127.0.0.1:{other.server_port}/x"}, asked))
        try:
            mcp.BASE = f"http://127.0.0.1:{first.server_port}"
            with self.assertRaisesRegex(RuntimeError, "HTTP 302"):
                mcp.get("/api/telemetry")
            self.assertEqual(elsewhere, [])
            # Control: the address that was asked gets the token and its answer is read.
            mcp.BASE = f"http://127.0.0.1:{other.server_port}"
            self.assertEqual(mcp.get("/api/telemetry"), {"ok": True})
            self.assertEqual(elsewhere, ["Bearer a-test-token"])
        finally:
            first.shutdown()
            other.shutdown()

    @unittest.skipUnless(shutil.which("openssl"), "needs openssl")
    def test_the_servers_own_certificate_is_trusted_by_the_ca_file(self):
        with tempfile.TemporaryDirectory() as work:
            cert, key = os.path.join(work, "cert.pem"), os.path.join(work, "key.pem")
            subprocess.run(["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "1", "-keyout", key, "-out", cert,
                            "-subj", "/CN=localhost", "-addext", "subjectAltName=IP:127.0.0.1"],
                           check=True, capture_output=True, env={**os.environ, "MSYS_NO_PATHCONV": "1"})
            context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
            context.load_cert_chain(cert, key)
            server = serve(answering(200, {}, []), context)
            try:
                mcp.BASE = f"https://127.0.0.1:{server.server_port}"
                with self.assertRaisesRegex(RuntimeError, "cannot reach"):
                    mcp.get("/api/telemetry")  # control: not trusted without the file
                os.environ["MAARSE_MCP_CA_FILE"] = cert
                self.assertEqual(mcp.get("/api/telemetry"), {"ok": True})
            finally:
                server.shutdown()


if __name__ == "__main__":
    unittest.main()
