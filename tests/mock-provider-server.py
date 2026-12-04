#!/usr/bin/env python3
"""Mock provider server for OMH-Droid emulator smoke tests.

Listens on 0.0.0.0:18080 (all interfaces). The emulator reaches it via
adb reverse (its own localhost:18080 forwards to the host), so the app
configures its provider base URL as http://localhost:18080. Binding
127.0.0.1 only refused the emulator's connections even though the
server was alive (run 46100550688: ConnectException to 10.0.2.2:18080).

Endpoints:
  POST /chat/completions  -> OpenAI-format reply "mock openai reply"
  POST /messages          -> Anthropic-format reply "mock anthropic reply"
  GET  /v1/models         -> model list
  POST /upload?file=<name> -> save the request body to ./uploads/<name>
    (lets the emulator test send screenshots back to the host, because
    the app's external files dir is deleted when Gradle uninstalls the
    app after the test run, so adb pull cannot retrieve them)

Logs method + path ONLY. Never logs headers or bodies, so no API key
or request content can leak into CI logs.
"""
import json
import os
import re
import subprocess
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlparse, parse_qs

HOST = "0.0.0.0"
PORT = 18080
UPLOAD_DIR = "uploads"


class Handler(BaseHTTPRequestHandler):
    def log_message(self, fmt, *args):
        # Log method + path only (self.command, self.path). Never headers/bodies.
        print(f"{self.command} {self.path}", flush=True)

    def _send_json(self, obj, status=200):
        body = json.dumps(obj).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        if self.path == "/dashboard-fixture":
            with open("dashboard-url.txt") as fixture, open("dashboard-fixture-token") as token:
                self._send_json({"address": fixture.readline().strip(), "mcpToken": token.read().strip()})
            return
        if self.path in ("/api/v1/ready", "/api/v1/capabilities"):
            if self.headers.get("Authorization") != "Bearer android-discovery-test-token-only-1234":
                self._send_json({"error": {"code": "unauthorized"}}, status=401)
            elif self.path.endswith("/ready"):
                self._send_json({"version": 1, "service": "gateway", "ready": True})
            else:
                self._send_json({"version": 1, "operations": ["ready", "capabilities"]})
            return
        if self.path == "/v1/models":
            self._send_json({"object": "list", "data": [
                {"id": "mock-openai-model", "object": "model"},
                {"id": "mock-anthropic-model", "object": "model"},
            ]})
        else:
            self._send_json({"error": "not found"}, status=404)

    def do_POST(self):
        # Drain the body without logging or inspecting it.
        length = int(self.headers.get("Content-Length") or 0)
        body = self.rfile.read(length) if length else b""
        parsed = urlparse(self.path)
        if parsed.path == "/finish-stream":
            with open("dashboard-input.fifo", "w") as release:
                release.write("finish\n")
            self._send_json({"ok": True})
            return
        if parsed.path == "/upload":
            # Save an uploaded file (e.g. a screenshot) to ./uploads/.
            # Sanitize the filename to block path traversal.
            name = parse_qs(parsed.query).get("file", ["upload.bin"])[0]
            name = re.sub(r"[^A-Za-z0-9._-]", "_", os.path.basename(name))
            os.makedirs(UPLOAD_DIR, exist_ok=True)
            with open(os.path.join(UPLOAD_DIR, name), "wb") as f:
                f.write(body)
            expected = {"openui-stream-complete.png": "finished",
                        "openui-stream-in-progress.png": "visible before completion"}.get(name)
            if expected:
                scan = subprocess.run(["tesseract", "stdin", "stdout", "--psm", "11"],
                                      input=body, capture_output=True, timeout=8, check=True)
                if expected not in " ".join(scan.stdout.decode().lower().split()):
                    self._send_json({"ok": False}, status=409)
                    return
            self._send_json({"ok": True, "file": name, "bytes": len(body)})
            return
        if parsed.path == "/chat/completions":
            self._send_json({
                "id": "chatcmpl-mock",
                "object": "chat.completion",
                "choices": [{"index": 0, "message": {
                    "role": "assistant", "content": "mock openai reply"}}],
            })
        elif parsed.path == "/messages":
            self._send_json({
                "id": "msg-mock",
                "type": "message",
                "role": "assistant",
                "content": [{"type": "text", "text": "mock anthropic reply"}],
            })
        else:
            self._send_json({"error": "not found"}, status=404)


if __name__ == "__main__":
    server = ThreadingHTTPServer((HOST, PORT), Handler)
    print(f"Mock provider server listening on {HOST}:{PORT}", flush=True)
    server.serve_forever()
