#!/usr/bin/env python3
"""Measure video timestamp gaps in an existing recording."""

import argparse
import json
import math
import subprocess
import tempfile


def frame_timing(lines, fps):
    if not math.isfinite(fps) or fps <= 0:
        raise ValueError("Expected fps must be positive and finite")
    previous = None
    first = None
    frames = 0
    missing = 0
    non_monotonic = 0
    gaps = 0
    max_gap = 0.0
    for line in lines:
        text = line.strip().split(",", 1)[0]
        if not text:
            continue
        try:
            timestamp = float(text)
            if not math.isfinite(timestamp):
                raise ValueError("Non-finite timestamp")
        except ValueError:
            missing += 1
            continue
        frames += 1
        if first is None:
            first = timestamp
        if previous is not None:
            delta = timestamp - previous
            if delta <= 0:
                non_monotonic += 1
            elif delta > 1.5 / fps:
                gaps += 1
            max_gap = max(max_gap, delta)
        previous = timestamp
    duration = previous - first if frames > 1 else 0
    return {
        "expected_fps": fps,
        "frames_with_timestamp": frames,
        "missing_or_invalid_timestamps": missing,
        "non_monotonic_timestamps": non_monotonic,
        "timestamp_gap_count": gaps,
        "max_timestamp_gap_ms": round(max_gap * 1000, 3),
        "timestamp_duration_seconds": round(duration, 3),
        "observed_fps": round((frames - 1) / duration, 3) if duration > 0 else None,
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("recording")
    parser.add_argument("--fps", type=float, required=True)
    args = parser.parse_args()
    if not math.isfinite(args.fps) or args.fps <= 0:
        parser.error("--fps must be positive and finite")
    with tempfile.TemporaryFile(mode="w+") as errors:
        process = subprocess.Popen(
            [
                "ffprobe", "-v", "error", "-select_streams", "v:0",
                "-show_entries", "frame=best_effort_timestamp_time",
                "-of", "csv=p=0", args.recording,
            ],
            stdout=subprocess.PIPE, stderr=errors, universal_newlines=True,
        )
        try:
            result = frame_timing(process.stdout, args.fps)
        finally:
            process.stdout.close()
        returncode = process.wait()
        errors.seek(0)
        detail = errors.read()
        if returncode != 0:
            parser.exit(1, "ffprobe failed: {}\n".format(detail.strip()))
        if not result["frames_with_timestamp"]:
            parser.exit(1, "No video frame timestamps found\n")
        result["ffprobe_reported_errors"] = bool(detail.strip())
    print(json.dumps(result, indent=2))


if __name__ == "__main__":
    main()
