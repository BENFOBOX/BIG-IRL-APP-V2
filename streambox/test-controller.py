#!/usr/bin/env python3
"""Short-lived, paired test queue bound to the Nano's Tailscale address."""

import argparse
import hmac
import json
import os
import re
import secrets
import ssl
import time
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path

HOME = Path.home() / ".config" / "bigirl-test-control"
MAX_BODY = 16384
TRANSPORT_MODES = (
    "rist_private", "rist_public", "rist_wifi", "rist_multipath", "srt_public",
    "srt_bonded", "srtla_wifi", "srtla_sim", "srtla_multipath",
)


def valid_destination(value):
    return (isinstance(value, str) and 0 < len(value) <= 1024
            and not any(c.isspace() for c in value))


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
                command.get("mode") == "source"
                and command.get("source") in ("camera", "test_video")
            )
            or (
                command.get("mode") in ("torch", "hud")
                and type(command.get("enabled")) is bool
            )
            or (
                command.get("mode") == "configure"
                and command.get("transport") in TRANSPORT_MODES
                and valid_destination(command.get("destination"))
            )
            or (
                command.get("mode") == "bitrate"
                and type(command.get("bitrate_kbps")) is int
                and 1000 <= command["bitrate_kbps"] <= 8000
            )
            or (
                command.get("mode") in TRANSPORT_MODES
                and type(command.get("adaptive", False)) is bool
                and type(command.get("limit_fps", True)) is bool
                and (not command.get("adaptive", False)
                     or command.get("mode") in (
                         "rist_private", "rist_public", "rist_wifi", "rist_multipath",
                         "srtla_wifi", "srtla_sim", "srtla_multipath",
                     ))
                and command.get("profile") in (
                    "RELIABLE_720P30", "SMOOTH_720P60", "QUALITY_1080P30", "MAXIMUM_1080P60"
                )
                and type(command.get("bitrate_kbps")) is int
                and 1000 <= command["bitrate_kbps"] <= 8000
                and type(command.get("duration_seconds")) is int
                and 10 <= command["duration_seconds"] <= 300
                and type(command.get("offline_grace_seconds", 15)) is int
                and 15 <= command.get("offline_grace_seconds", 15) <= 120
                and (command.get("offline_grace_seconds", 15) == 15 or
                     command["offline_grace_seconds"] <= command["duration_seconds"])
                and ("destination" not in command or
                     (valid_destination(command["destination"])
                      and "rist_rtt_drop_ms" not in command
                      and "srtla_latency_ms" not in command))
                and (command["mode"] != "srt_bonded" or "destination" in command)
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


RECORDINGS = Path.home() / "bigirl-recordings"
SAFE_NOTE = re.compile(r"[^a-z0-9]+")


def label_recording(parser, explicit_note):
    """Renames the newest unlabelled recording after the last queued test."""
    info_path = HOME / "last-test.json"
    if not info_path.exists():
        parser.error("No queued test to label")
    info = json.loads(info_path.read_text(encoding="utf-8"))
    candidates = sorted(
        (p for p in RECORDINGS.glob("bigirl-*.ts")
         if "--" not in p.name and p.stat().st_mtime >= info["queued_at"]),
        key=lambda p: p.stat().st_mtime,
    )
    if not candidates:
        parser.error("No unlabelled recording from the last test")
    source = candidates[-1]
    note = SAFE_NOTE.sub("-", (explicit_note or info.get("note") or "").lower()).strip("-")
    parts = [
        info["mode"].replace("_", "-"),
        info["profile"].lower().replace("_", "-"),
        "target{}kbps".format(info["bitrate_kbps"]),
        "{}s".format(info["duration_seconds"]),
    ]
    if info.get("srtla_latency_ms"):
        parts.append("latency{}ms".format(info["srtla_latency_ms"]))
    if note:
        parts.append(note)
    name = source.name[:-3]
    if info["mode"].startswith("srtla"):
        name = name.replace("bigirl-rist-", "bigirl-srtla-", 1)
    target = source.with_name("{}--{}.ts".format(name, "--".join(parts)))
    source.rename(target)
    print(target.name)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("action", choices=(
        "serve", "queue", "configure", "source", "torch", "hud", "stop", "bitrate", "status", "label",
    ))
    parser.add_argument("--note", help="Short description such as sim-off-on; used in the recording name")
    parser.add_argument("--bind", default="100.68.249.56")
    parser.add_argument("--port", type=int, default=8091)
    parser.add_argument("--mode", choices=TRANSPORT_MODES)
    parser.add_argument("--profile", choices=(
        "RELIABLE_720P30", "SMOOTH_720P60", "QUALITY_1080P30", "MAXIMUM_1080P60",
    ))
    parser.add_argument("--bitrate-kbps", type=int, default=3500)
    parser.add_argument("--duration-seconds", type=int, default=30)
    parser.add_argument("--offline-grace-seconds", type=int, default=15)
    parser.add_argument("--destination")
    parser.add_argument("--unlimited-source-fps", action="store_true")
    parser.add_argument("--source", choices=("camera", "test_video"))
    parser.add_argument("--torch", choices=("on", "off"))
    parser.add_argument("--hud", choices=("on", "off"))
    parser.add_argument("--adaptive", action="store_true")
    parser.add_argument("--rist-rtt-drop-ms", type=int)
    parser.add_argument("--srtla-latency-ms", type=int)
    args = parser.parse_args()
    if args.action != "queue" and (
        args.rist_rtt_drop_ms is not None or args.srtla_latency_ms is not None
        or (args.destination is not None and args.action != "configure")
        or args.offline_grace_seconds != 15
        or args.unlimited_source_fps
    ):
        parser.error("Test destination, offline grace and tuning are only valid when queueing a test")
    os.umask(0o077)
    if args.note is not None and args.action not in ("queue", "label"):
        parser.error("--note is only valid when queueing or labelling a test")
    if args.action == "label":
        label_recording(parser, args.note)
        return
    if args.action == "status":
        path = HOME / "status.json"
        print(path.read_text(encoding="utf-8") if path.exists() else "No phone status yet")
        return
    if args.action in ("queue", "configure", "source", "torch", "hud", "stop", "bitrate"):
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
        if args.action in ("configure", "source") and status.get("wants_streaming"):
            parser.error("Stop streaming before changing a destination or source")
        command = {
            "id": secrets.token_hex(8),
            "session": status["session"],
            "mode": args.action if args.action in ("configure", "source", "torch", "hud", "stop", "bitrate") else args.mode,
            "profile": args.profile,
            "bitrate_kbps": args.bitrate_kbps,
            "duration_seconds": args.duration_seconds,
            "adaptive": args.adaptive,
            "expires_at": int(time.time()) + 60,
        }
        if args.action == "queue":
            command["offline_grace_seconds"] = args.offline_grace_seconds
            command["limit_fps"] = not args.unlimited_source_fps
            if args.destination is not None:
                command["destination"] = args.destination
        elif args.action == "configure":
            command["transport"] = args.mode
            command["destination"] = args.destination
        elif args.action == "source":
            command["source"] = args.source
        elif args.action in ("torch", "hud"):
            value = args.torch if args.action == "torch" else args.hud
            command["enabled"] = {"on": True, "off": False}.get(value)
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
        if args.action == "queue":
            write_json(HOME / "last-test.json", {
                "mode": args.mode, "profile": args.profile,
                "bitrate_kbps": args.bitrate_kbps,
                "duration_seconds": args.duration_seconds,
                "srtla_latency_ms": args.srtla_latency_ms,
                "note": args.note or "", "queued_at": time.time(),
            })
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
