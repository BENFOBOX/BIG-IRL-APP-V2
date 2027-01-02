#!/usr/bin/env python3
"""Logs the phone's test status once a second so render-hud.py can overlay it on a recording."""

import argparse
import json
import time
from pathlib import Path

HOME = Path.home() / ".config" / "bigirl-test-control"
DROP = ("app_events", "rist_trace", "session", "id")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("output")
    parser.add_argument("--seconds", type=int, default=600)
    parser.add_argument("--interval", type=float, default=1.0)
    args = parser.parse_args()
    end = time.time() + args.seconds
    with open(args.output, "a", encoding="utf-8") as out:
        while time.time() < end:
            try:
                status = json.loads((HOME / "status.json").read_text(encoding="utf-8"))
            except (OSError, ValueError):
                status = None
            if isinstance(status, dict):
                sample = {k: v for k, v in status.items() if k not in DROP}
                sample["t"] = time.time()
                out.write(json.dumps(sample) + "\n")
                out.flush()
            time.sleep(args.interval)


if __name__ == "__main__":
    main()
