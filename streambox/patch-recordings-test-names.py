#!/usr/bin/env python3
"""Allow explicitly labelled test filenames in the deployed recordings manager."""

import ast
import sys
from pathlib import Path


OLD_TS = r'^bigirl-(?:rist-)?[0-9_-]+\.ts$'
OLD_MP4 = r'^bigirl-(?:rist-)?[0-9_-]+\.mp4$'
PREVIOUS_SUFFIX = (
    r'(?:--(?:rist|srtla)-(?:wifi|sim|wifi-sim)'
    r'--target(?:720p30|1080p60)--start[0-9]{4}kbps--(?:fixed|adaptive))?'
)
PREVIOUS_TS = r'^bigirl-(?:rist-)?[0-9_-]+?' + PREVIOUS_SUFFIX + r'\.ts$'
PREVIOUS_MP4 = r'^bigirl-(?:rist-)?[0-9_-]+?' + PREVIOUS_SUFFIX + r'\.mp4$'
SUFFIX = (
    r'(?:--(?:rist|srtla|srt)-(?:wifi|sim|wifi-sim)'
    r'--target(?:720p30|1080p60)--start[0-9]{4}kbps--(?:fixed|adaptive))?'
)
NEW_TS = r'^bigirl-(?:rist-)?[0-9_-]+?' + SUFFIX + r'\.ts$'
NEW_MP4 = r'^bigirl-(?:rist-)?[0-9_-]+?' + SUFFIX + r'\.mp4$'


def patch(source):
    ast.parse(source)
    candidates = [(OLD_TS, OLD_MP4), (PREVIOUS_TS, PREVIOUS_MP4)]
    matches = [(ts, mp4) for ts, mp4 in candidates
               if source.count(ts) == 1 and source.count(mp4) == 1]
    if len(matches) != 1:
        raise ValueError("Unrecognised recordings manager; refusing to patch")
    ts, mp4 = matches[0]
    result = source.replace(ts, NEW_TS, 1).replace(mp4, NEW_MP4, 1)
    ast.parse(result)
    return result


def main():
    if len(sys.argv) != 3:
        raise SystemExit("Usage: patch-recordings-test-names.py INPUT OUTPUT")
    source, output = (Path(arg) for arg in sys.argv[1:])
    if source.resolve() == output.resolve():
        raise SystemExit("Input and output must be different files")
    output.write_text(patch(source.read_text(encoding="utf-8")), encoding="utf-8")


if __name__ == "__main__":
    main()
