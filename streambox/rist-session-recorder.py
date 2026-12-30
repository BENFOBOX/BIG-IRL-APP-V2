#!/usr/bin/env python3

import datetime
import json
import os
import select
import signal
import socket
import sys
import time

MEDIA_HOST = "127.0.0.1"
MEDIA_PORT = 11002

CONTROL_HOST = "127.0.0.1"
CONTROL_PORT = 11003

FORWARD_HOST = "127.0.0.1"
FORWARD_PORT = 11001

RECORDING_DIR = (
    "/home/benfobox/bigirl-recordings"
)

STATE_FILE = (
    "/home/benfobox/"
    ".bigirl-rist-session-state.json"
)

RECEIVE_SIZE = 65535
MIN_RECORDING_BYTES = 188
# A session armed by Start ends on Stop, or after this long without media.
IDLE_TIMEOUT_SECONDS = 300

running = True
session_active = False
session_started_at = None

recording_file = None
recording_path = None
recording_bytes = 0

last_media_at = None


def log(message):
    print(
        "[RIST-SESSION-RECORDER] " + message,
        flush=True,
    )


def stop_requested(signum, frame):
    global running

    running = False


def write_state():
    temporary = STATE_FILE + ".tmp"

    state = {
        "session_active": session_active,
        "session_started_at": session_started_at,
        "recording_open": (
            recording_file is not None
        ),
        "recording": (
            os.path.basename(recording_path)
            if recording_path
            else ""
        ),
        "recording_path": (
            recording_path or ""
        ),
        "recording_bytes": recording_bytes,
        "last_media_at": last_media_at,
    }

    with open(temporary, "w") as handle:
        json.dump(state, handle)

    os.replace(
        temporary,
        STATE_FILE,
    )


def make_recording_path():
    timestamp = datetime.datetime.now().strftime(
        "%Y-%m-%d_%H-%M-%S"
    )

    base_path = os.path.join(
        RECORDING_DIR,
        "bigirl-rist-{}.ts".format(timestamp),
    )

    if not os.path.exists(base_path):
        return base_path

    counter = 1

    while True:
        candidate = os.path.join(
            RECORDING_DIR,
            "bigirl-rist-{}-{:02d}.ts".format(
                timestamp,
                counter,
            ),
        )

        if not os.path.exists(candidate):
            return candidate

        counter += 1


def open_recording():
    global recording_file
    global recording_path
    global recording_bytes

    if recording_file is not None:
        return

    recording_path = make_recording_path()

    recording_file = open(
        recording_path,
        "wb",
        buffering=0,
    )

    recording_bytes = 0

    log(
        "recording opened: {}".format(
            recording_path
        )
    )

    write_state()


def close_recording(reason):
    global recording_file
    global recording_path
    global recording_bytes

    if recording_file is None:
        write_state()
        return

    path = recording_path
    size = recording_bytes

    try:
        recording_file.flush()
        os.fsync(
            recording_file.fileno()
        )
    finally:
        recording_file.close()

    recording_file = None
    recording_path = None
    recording_bytes = 0

    if size < MIN_RECORDING_BYTES:
        try:
            os.remove(path)
        except FileNotFoundError:
            pass

        log(
            "discarded short recording: "
            "{} bytes, reason={}".format(
                size,
                reason,
            )
        )
    else:
        log(
            "recording finalised: "
            "{} bytes, reason={}, file={}".format(
                size,
                reason,
                path,
            )
        )

    write_state()


def start_session():
    global session_active
    global session_started_at

    if session_active:
        log(
            "start ignored: session already active"
        )
        write_state()
        return "already_active"

    session_active = True
    session_started_at = time.time()

    log("session armed by app Start")

    write_state()

    return "started"


def stop_session(reason="app Stop"):
    global session_active
    global session_started_at

    was_active = session_active

    session_active = False
    session_started_at = None

    close_recording(
        reason
    )

    if was_active:
        log("session stopped by {}".format(reason))
        return "stopped"

    log(
        "stop received while session inactive"
    )

    return "already_stopped"


def expire_idle_session(now):
    if not session_active:
        return

    last_activity = max(
        session_started_at,
        last_media_at or 0,
    )

    if now - last_activity >= IDLE_TIMEOUT_SECONDS:
        stop_session("idle timeout")


def handle_control(payload):
    command = (
        payload.decode(
            "utf-8",
            errors="ignore",
        )
        .strip()
        .lower()
    )

    if command == "start":
        return start_session()

    if command == "stop":
        return stop_session()

    if command == "status":
        write_state()
        return "status"

    log(
        "unknown control command: {}".format(
            command
        )
    )

    return "unknown"


def main():
    global recording_bytes
    global last_media_at

    os.makedirs(
        RECORDING_DIR,
        exist_ok=True,
    )

    signal.signal(
        signal.SIGTERM,
        stop_requested,
    )

    signal.signal(
        signal.SIGINT,
        stop_requested,
    )

    media_socket = socket.socket(
        socket.AF_INET,
        socket.SOCK_DGRAM,
    )

    media_socket.setsockopt(
        socket.SOL_SOCKET,
        socket.SO_REUSEADDR,
        1,
    )

    media_socket.setsockopt(
        socket.SOL_SOCKET,
        socket.SO_RCVBUF,
        4 * 1024 * 1024,
    )

    media_socket.bind(
        (
            MEDIA_HOST,
            MEDIA_PORT,
        )
    )

    control_socket = socket.socket(
        socket.AF_INET,
        socket.SOCK_DGRAM,
    )

    control_socket.setsockopt(
        socket.SOL_SOCKET,
        socket.SO_REUSEADDR,
        1,
    )

    control_socket.bind(
        (
            CONTROL_HOST,
            CONTROL_PORT,
        )
    )

    forward_socket = socket.socket(
        socket.AF_INET,
        socket.SOCK_DGRAM,
    )

    forward_socket.setsockopt(
        socket.SOL_SOCKET,
        socket.SO_SNDBUF,
        4 * 1024 * 1024,
    )

    write_state()

    log(
        "media 127.0.0.1:{}; "
        "control 127.0.0.1:{}; "
        "forwarding 127.0.0.1:{}".format(
            MEDIA_PORT,
            CONTROL_PORT,
            FORWARD_PORT,
        )
    )

    log(
        "recordings start on app Start and end on app Stop "
        "or after {}s without media".format(
            IDLE_TIMEOUT_SECONDS
        )
    )

    try:
        while running:
            expire_idle_session(time.time())

            readable, _, _ = select.select(
                [
                    media_socket,
                    control_socket,
                ],
                [],
                [],
                1.0,
            )

            for ready_socket in readable:
                if ready_socket is control_socket:
                    payload, address = (
                        control_socket.recvfrom(
                            4096
                        )
                    )

                    result = handle_control(
                        payload
                    )

                    try:
                        control_socket.sendto(
                            result.encode("utf-8"),
                            address,
                        )
                    except OSError:
                        pass

                    continue

                payload, address = (
                    media_socket.recvfrom(
                        RECEIVE_SIZE
                    )
                )

                if not payload:
                    continue

                last_media_at = time.time()

                try:
                    forward_socket.sendto(
                        payload,
                        (
                            FORWARD_HOST,
                            FORWARD_PORT,
                        ),
                    )
                except OSError as error:
                    log(
                        "monitor forwarding failed: "
                        "{}".format(error)
                    )

                if not session_active:
                    continue

                if recording_file is None:
                    open_recording()

                try:
                    recording_file.write(
                        payload
                    )

                    recording_bytes += len(
                        payload
                    )
                except Exception as error:
                    log(
                        "recording write failed: "
                        "{}".format(error)
                    )

                    close_recording(
                        "write failure"
                    )

                # Do not write the JSON state file for every
                # UDP media packet. At 1080p60 this caused severe
                # packet loss and incomplete H.264 recordings.

    finally:
        close_recording(
            "recorder service stopped"
        )

        media_socket.close()
        control_socket.close()
        forward_socket.close()

        log("stopped")


if __name__ == "__main__":
    try:
        main()
    except Exception as error:
        log(
            "fatal error: {}".format(error)
        )
        sys.exit(1)
