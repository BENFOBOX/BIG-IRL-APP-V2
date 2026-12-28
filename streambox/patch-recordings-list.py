#!/usr/bin/env python3
"""Prepare a guarded patch for the deployed StreamBox recordings manager."""

import ast
import sys
from pathlib import Path


def patch(source):
    ast.parse(source)
    old_probe = "                    duration, video = self.probe(recording_path)\n"
    new_probe = '                    duration, video = "Not calculated", "Not calculated"\n'
    old_labels = "              • ${item.duration}\n              • ${item.video}\n"
    if source.count(old_probe) != 1 or source.count(old_labels) != 1:
        raise ValueError("Unrecognised recordings manager; refusing to patch")
    result = source.replace(old_probe, new_probe, 1).replace(old_labels, "", 1)
    ast.parse(result)
    return result


def main():
    if len(sys.argv) != 3:
        raise SystemExit("Usage: patch-recordings-list.py INPUT OUTPUT")
    source, output = (Path(arg) for arg in sys.argv[1:])
    if source.resolve() == output.resolve():
        raise SystemExit("Input and output must be different files")
    output.write_text(patch(source.read_text(encoding="utf-8")), encoding="utf-8")


if __name__ == "__main__":
    main()
