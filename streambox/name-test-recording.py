#!/usr/bin/env python3
"""Name a finished, isolated test recording using its confirmed settings."""

import argparse
import os
import re
import subprocess
from pathlib import Path


ORIGINAL_NAME = re.compile(r"^bigirl-(?:rist-)?[0-9_-]+\.ts$")


def name_recording(path, protocol, links, profile, bitrate, adaptive):
    path = Path(path)
    if not ORIGINAL_NAME.fullmatch(path.name) or path.is_symlink() or not path.is_file():
        raise ValueError("Expected an existing, unlabelled BIG IRL recording")
    if protocol not in ("rist", "srtla", "srt") or links not in ("wifi", "sim", "wifi-sim"):
        raise ValueError("Unknown protocol or link mode")
    if profile not in ("720p30", "1080p60") or not 1000 <= bitrate <= 8000:
        raise ValueError("Unknown target profile or starting bitrate")
    if protocol == "rist" and not path.name.startswith("bigirl-rist-"):
        raise ValueError("RIST tests must use a RIST receiver recording")
    if protocol in ("srtla", "srt") and path.name.startswith("bigirl-rist-"):
        raise ValueError("SRT and SRTLA tests cannot use a RIST receiver recording")
    if os.geteuid() != 0:
        raise ValueError("Run as root to check whether the recording is open")
    check = subprocess.run(
        ["fuser", "-s", str(path)], stdout=subprocess.DEVNULL, stderr=subprocess.PIPE
    )
    if check.returncode != 1 or check.stderr:
        raise ValueError("Recording is open or its open-file status could not be verified")
    suffix = "--{}-{}--target{}--start{}kbps--{}".format(
        protocol, links, profile, bitrate, "adaptive" if adaptive else "fixed"
    )
    target = path.with_name(path.stem + suffix + path.suffix)
    os.link(str(path), str(target), follow_symlinks=False)
    try:
        os.unlink(str(path))
    except OSError:
        os.unlink(str(target))
        raise
    return target


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("recording")
    parser.add_argument("--protocol", required=True, choices=("rist", "srtla", "srt"))
    parser.add_argument("--links", required=True, choices=("wifi", "sim", "wifi-sim"))
    parser.add_argument("--profile", required=True, choices=("720p30", "1080p60"))
    parser.add_argument("--bitrate-kbps", required=True, type=int)
    parser.add_argument("--adaptive", action="store_true")
    args = parser.parse_args()
    try:
        print(name_recording(args.recording, args.protocol, args.links, args.profile,
                             args.bitrate_kbps, args.adaptive))
    except (OSError, ValueError) as error:
        parser.exit(1, str(error) + "\n")


if __name__ == "__main__":
    main()
