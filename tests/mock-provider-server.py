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
import time
from threading import Event
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlparse, parse_qs

HOST = "0.0.0.0"
PORT = 18080
UPLOAD_DIR = "uploads"
NATIVE_GATES = {
    "card": {step: Event() for step in ("start", "preview", "end")},
    "unsafe": {step: Event() for step in ("start", "preview", "end", "finish")},
    "stop": {step: Event() for step in ("start", "end")},
}
# Keep each test scenario bounded, but do not turn a slow emulator frame
# into a test-provider EOF. Only the explicit driver gate releases text.
NATIVE_STREAM_SECONDS = 150
NATIVE_HEARTBEAT_SECONDS = 1
NATIVE_PROMPTS = {
    "Native streaming card": "card",
    "Native streaming unsafe tail": "unsafe",
    "Native streaming stop": "stop",
}
NATIVE_CARD_PREFIX = 'root = Stack([card])\ncard = Card(['
NATIVE_CARD_CLOSE = 'CardHeader("Native completion", "Real partial stream"), Table([Col("Task", ["Build"]), Col("State", ["Passed"])])])'
NATIVE_UNSUPPORTED_SUFFIX = '\nunsafe = Button("Must remain text", @action("unavailable"))'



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

    def _native_stream(self, mode):
        gates = NATIVE_GATES[mode]
        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream")
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        def send_delta(text):
            event = {"choices": [{"index": 0, "delta": {"content": text}}]}
            self.wfile.write(b"data: " + json.dumps(event).encode() + b"\n\n")
            self.wfile.flush()
        # Comments are real SSE keepalives, not text deltas. Flush them while
        # awaiting the driver so the app's production socket timeout stays intact.
        deadline = time.monotonic() + NATIVE_STREAM_SECONDS
        def wait_for(step):
            while not gates[step].is_set():
                remaining = deadline - time.monotonic()
                if remaining <= 0:
                    print(f"Native SSE fixture timed out: {mode}/{step}", flush=True)
                    return False
                if gates[step].wait(min(remaining, NATIVE_HEARTBEAT_SECONDS)):
                    break
                self.wfile.write(b": waiting\n\n")
                self.wfile.flush()
            return True

        try:
            if not wait_for("start"):
                return
            if mode == "stop":
                send_delta("Partial response before Stop.")
                if not wait_for("end"):
                    return
                send_delta(" LATE FIXTURE FRAME MUST NOT BECOME A REPLY")
            else:
                send_delta(NATIVE_CARD_PREFIX)
                if not wait_for("preview"):
                    return
                send_delta(NATIVE_CARD_CLOSE)
                # The candidate can now validate and display the whole card; DONE is held off.
                if not wait_for("end"):
                    return
                if mode == "unsafe":
                    send_delta(NATIVE_UNSUPPORTED_SUFFIX)
                    if not wait_for("finish"):
                        return
            self.wfile.write(b"data: [DONE]\n\n")
            self.wfile.flush()
        except (BrokenPipeError, ConnectionResetError):
            # Expected when the app stops its in-flight reply.
            return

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
        gate = re.fullmatch(r"/native-stream/(card|unsafe|stop)/(start|preview|end|finish)", parsed.path)
        if gate:
            event = NATIVE_GATES[gate[1]].get(gate[2])
            if event is None:
                self._send_json({"error": "not applicable"}, status=404)
            else:
                event.set()
                self._send_json({"ok": True})
            return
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
            try:
                request = json.loads(body)
                prompt = request.get("messages", [{}])[-1].get("content")
                mode = NATIVE_PROMPTS.get(prompt) if isinstance(prompt, str) else None
                if request.get("stream") is True and mode:
                    self._native_stream(mode)
                    return
                if prompt == "Native provider error":
                    self._send_json({"error": {"message": "TEST ONLY provider response not for display"}}, status=503)
                    return
            except (ValueError, TypeError, IndexError, AttributeError):
                pass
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
