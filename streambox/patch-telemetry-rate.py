#!/usr/bin/env python3
"""Prepare a patched copy of an existing StreamBox telemetry API."""

import ast
import sys
from pathlib import Path


def patch(source, installer):
    ast.parse(source)
    if "class RecordingRate:" in source or "recording_rate = RecordingRate()" in source:
        raise ValueError("Telemetry API already has a recording-rate sampler")
    marker = "def snapshot():\n"
    if source.count(marker) != 1:
        raise ValueError("Expected exactly one telemetry snapshot")
    prefix, snapshot = source.split(marker, 1)
    start = snapshot.find("    elapsed = ")
    end = snapshot.find("    width, height, fps = probe(path)")
    if start < 0 or end < start:
        raise ValueError("Unrecognised telemetry sampling code")
    old_rate = snapshot[start:end]
    required = ("last_path", "last_size", "last_time", "rate_samples", "received_kbps")
    if not all(name in old_rate for name in required):
        raise ValueError("Unrecognised telemetry sampling state")
    if "import time\n" not in prefix:
        raise ValueError("Telemetry API is missing its time import")
    start_class = installer.index("class RecordingRate:\n")
    end_class = installer.index("\nRECORDING_DIR =", start_class)
    rate_class = installer[start_class:end_class]
    result = (
        prefix + rate_class + "\n\nrecording_rate = RecordingRate()\n\n\n" + marker +
        snapshot[:start] +
        "    received_kbps = recording_rate.sample(path, size, time.monotonic())\n\n" +
        snapshot[end:]
    )
    ast.parse(result)
    return result


def main():
    if len(sys.argv) != 3:
        raise SystemExit("Usage: patch-telemetry-rate.py INPUT OUTPUT")
    source, output = (Path(arg) for arg in sys.argv[1:])
    if source.resolve() == output.resolve():
        raise SystemExit("Input and output must be different files")
    installer = Path(__file__).with_name("install-telemetry-api.sh").read_text()
    output.write_text(patch(source.read_text(), installer))


if __name__ == "__main__":
    main()
