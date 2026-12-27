#!/usr/bin/env python3
"""Short-lived, paired test queue bound to the Nano's Tailscale address."""

import argparse
import hmac
import json
import os
import secrets
import ssl
import time
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path

HOME = Path.home() / ".config" / "bigirl-test-control"
MAX_BODY = 16384


def valid_command(command):
    return (
        isinstance(command, dict)
        and isinstance(command.get("id"), str)
        and 1 <= len(command["id"]) <= 64
        and isinstance(command.get("session"), str)
        and 1 <= len(command["session"]) <= 64
        and (
            command.get("mode") == "stop"
            or (
                command.get("mode") == "bitrate"
                and type(command.get("bitrate_kbps")) is int
                and 1000 <= command["bitrate_kbps"] <= 8000
            )
            or (
                command.get("mode") in (
                    "rist_private", "rist_public", "rist_wifi", "rist_multipath", "srt_public",
                    "srtla_wifi", "srtla_sim", "srtla_multipath",
                )
                and type(command.get("adaptive", False)) is bool
                and (not command.get("adaptive", False)
                     or command.get("mode") in (
                         "rist_private", "rist_public", "rist_wifi", "rist_multipath",
                         "srtla_wifi", "srtla_sim", "srtla_multipath",
                     ))
                and command.get("profile") in ("RELIABLE_720P30", "MAXIMUM_1080P60")
                and type(command.get("bitrate_kbps")) is int
                and 1000 <= command["bitrate_kbps"] <= 8000
                and type(command.get("duration_seconds")) is int
                and 10 <= command["duration_seconds"] <= 60
                and ("rist_rtt_drop_ms" not in command or
                     (command["mode"] == "rist_multipath"
                      and type(command["rist_rtt_drop_ms"]) is int
                      and 200 <= command["rist_rtt_drop_ms"] <= 5000))
                and ("srtla_latency_ms" not in command or
                     (command["mode"] in ("srtla_wifi", "srtla_sim", "srtla_multipath")
                      and type(command["srtla_latency_ms"]) is int
                      and 120 <= command["srtla_latency_ms"] <= 5000))
            )
        )
        and type(command.get("expires_at")) is int
        and int(time.time()) < command["expires_at"] <= int(time.time()) + 120
    )


def write_json(path, data):
    temporary = path.with_suffix(".tmp")
    temporary.write_text(json.dumps(data), encoding="utf-8")
    os.chmod(str(temporary), 0o600)
    os.replace(str(temporary), str(path))


class Handler(BaseHTTPRequestHandler):
    def log_message(self, format, *args):
        pass

    def authorized(self):
        supplied = self.headers.get("Authorization", "")
        token = (HOME / "token").read_text(encoding="utf-8").strip()
        return hmac.compare_digest(supplied, "Bearer " + token)

    def respond(self, code, payload):
        data = json.dumps(payload).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        if self.path != "/v1/next" or not self.authorized():
            return self.respond(403, {})
        path = HOME / "command.json"
        command = None
        if path.exists():
            try:
                candidate = json.loads(path.read_text(encoding="utf-8"))
                if valid_command(candidate):
                    command = candidate
            finally:
                path.unlink()
        self.respond(200, {"command": command})

    def do_POST(self):
        if self.path != "/v1/status" or not self.authorized():
            return self.respond(403, {})
        try:
            length = int(self.headers.get("Content-Length", "0"))
            if not 0 < length <= MAX_BODY:
                return self.respond(400, {})
            data = json.loads(self.rfile.read(length).decode("utf-8"))
            if not isinstance(data, dict):
                raise ValueError("status is not an object")
            data["received_at"] = int(time.time())
            write_json(HOME / "status.json", data)
        except (ValueError, UnicodeDecodeError):
            return self.respond(400, {})
        self.respond(200, {"ok": True})


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("action", choices=("serve", "queue", "stop", "bitrate", "status"))
    parser.add_argument("--bind", default="100.68.249.56")
    parser.add_argument("--port", type=int, default=8091)
    parser.add_argument("--mode", choices=(
        "rist_private", "rist_public", "rist_wifi", "rist_multipath", "srt_public",
        "srtla_wifi", "srtla_sim", "srtla_multipath",
    ))
    parser.add_argument("--profile", choices=("RELIABLE_720P30", "MAXIMUM_1080P60"))
    parser.add_argument("--bitrate-kbps", type=int, default=3500)
    parser.add_argument("--duration-seconds", type=int, default=30)
    parser.add_argument("--adaptive", action="store_true")
    parser.add_argument("--rist-rtt-drop-ms", type=int)
    parser.add_argument("--srtla-latency-ms", type=int)
    args = parser.parse_args()
    if args.action != "queue" and (args.rist_rtt_drop_ms is not None or args.srtla_latency_ms is not None):
        parser.error("Transport tuning is only valid when queueing a test")
    os.umask(0o077)
    if args.action == "status":
        path = HOME / "status.json"
        print(path.read_text(encoding="utf-8") if path.exists() else "No phone status yet")
        return
    if args.action in ("queue", "stop", "bitrate"):
        status_path = HOME / "status.json"
        if not status_path.exists():
            parser.error("No active paired phone")
        status = json.loads(status_path.read_text(encoding="utf-8"))
        if not isinstance(status.get("session"), str):
            parser.error("No active paired phone")
        if args.action != "stop" and int(time.time()) - status.get("received_at", 0) > 10:
            parser.error("Phone status is stale")
        if args.action == "bitrate" and not status.get("wants_streaming"):
            parser.error("No active test stream")
        command = {
            "id": secrets.token_hex(8),
            "session": status["session"],
            "mode": args.action if args.action in ("stop", "bitrate") else args.mode,
            "profile": args.profile,
            "bitrate_kbps": args.bitrate_kbps,
            "duration_seconds": args.duration_seconds,
            "adaptive": args.adaptive,
            "expires_at": int(time.time()) + 60,
        }
        if args.rist_rtt_drop_ms is not None:
            command["rist_rtt_drop_ms"] = args.rist_rtt_drop_ms
        if args.srtla_latency_ms is not None:
            command["srtla_latency_ms"] = args.srtla_latency_ms
        if not valid_command(command):
            parser.error("Invalid test parameters")
        path = HOME / "command.json"
        if path.exists() and args.action != "stop":
            parser.error("A command is already queued")
        write_json(path, command)
        print("Queued", command["id"])
        return
    server = HTTPServer((args.bind, args.port), Handler)
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.options |= ssl.OP_NO_TLSv1 | ssl.OP_NO_TLSv1_1
    context.load_cert_chain(str(HOME / "cert.pem"), str(HOME / "key.pem"))
    server.socket = context.wrap_socket(server.socket, server_side=True)
    server.serve_forever()


if __name__ == "__main__":
    main()
