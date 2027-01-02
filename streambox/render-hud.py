#!/usr/bin/env python3
"""Burns a status HUD (Wi-Fi/SIM state, bitrate, FPS, RTT, loss) onto a copy of a test recording.

The HUD comes from the samples written by test-sampler.py. The recording's start time is read
from its filename, so alignment is approximate (about a second); use --offset to nudge it.
"""

import argparse
import datetime
import json
import re
import subprocess
import sys
import tempfile
from pathlib import Path

GREEN = "&H50D050&"
RED = "&H4040FF&"
AMBER = "&H30B0FF&"
WHITE = "&HFFFFFF&"


def start_time(recording):
    match = re.search(r"(\d{4}-\d\d-\d\d_\d\d-\d\d-\d\d)", recording.name)
    if not match:
        sys.exit("No timestamp in the recording name")
    local = datetime.datetime.strptime(match.group(1), "%Y-%m-%d_%H-%M-%S")
    return local.timestamp()


def ass_time(seconds):
    seconds = max(seconds, 0)
    return "{}:{:02d}:{:05.2f}".format(
        int(seconds // 3600), int(seconds % 3600 // 60), seconds % 60
    )


def colour(text, value):
    return "{{\\c{}}}{}{{\\c{}}}".format(value, text, WHITE)


def path_state(sample, name):
    """Returns (up, tx_kbps, rtt_ms, loss_permille) for 'wifi' or 'sim'."""
    mode = str(sample.get("mode", ""))
    available = sample.get("wifi_available" if name == "wifi" else "cellular_available")
    tx = sample.get("{}_tx_kbps".format(name), -1)
    feedback = {f.get("path"): f for f in sample.get("link_feedback") or []}.get(name, {})
    if mode.startswith("RIST"):
        up = bool(sample.get("rist_path_mask", 0) & (1 if name == "wifi" else 2))
    else:
        links, total = sample.get("srtla_links", 0), sample.get("srtla_links_total", 0)
        up = bool(available) and links > 0 and (links >= total > 0 or tx > 0)
    return up, tx, feedback.get("rtt_ms"), feedback.get("loss_permille")


def path_text(sample, name, label):
    up, tx, rtt, loss = path_state(sample, name)
    parts = [colour("{} {}".format(label, "UP" if up else "DOWN"), GREEN if up else RED)]
    if up and tx is not None and tx >= 0:
        parts.append("{} kbps".format(tx))
    if up and rtt is not None:
        parts.append("rtt {} ms".format(rtt))
    if up and loss:
        parts.append("loss {:.1f}%".format(loss / 10.0))
    return "  ".join(parts)


def hud_text(sample, elapsed):
    mode = str(sample.get("mode", "?"))
    links = sample.get("srtla_links" if mode.startswith("SRTLA") else "rist_links", 0)
    total = sample.get("srtla_links_total") or 2
    bitrate = sample.get("bitrate_kbps", 0)
    target = sample.get("target_kbps", 0)
    fps = sample.get("encoder_fps", -1)
    fps_col = GREEN if fps >= 55 else AMBER if fps >= 30 else RED
    ui = str(sample.get("app_ui", ""))
    app = "app FOREGROUND" if "foreground=true" in ui else "app BACKGROUND"
    lines = [
        "{}  {}  {}  t={}:{:02d}".format(
            mode, sample.get("profile", ""), app, int(elapsed // 60), int(elapsed % 60)
        ),
        path_text(sample, "wifi", "WI-FI") + "      " + path_text(sample, "sim", "SIM"),
        "sending {} / target {} kbps   {}   links {}/{}".format(
            bitrate, target, colour("{} FPS".format(fps), fps_col), links, total
        ),
        str(sample.get("message", ""))[:90],
    ]
    return "\\N".join(lines)


def build_ass(samples, start, offset, duration):
    header = (
        "[Script Info]\nScriptType: v4.00+\nPlayResX: 1920\nPlayResY: 1080\n\n"
        "[V4+ Styles]\nFormat: Name,Fontname,Fontsize,PrimaryColour,OutlineColour,BackColour,"
        "Bold,Italic,Underline,StrikeOut,ScaleX,ScaleY,Spacing,Angle,BorderStyle,Outline,"
        "Shadow,Alignment,MarginL,MarginR,MarginV,Encoding\n"
        "Style: Hud,DejaVu Sans,34,&HFFFFFF&,&H000000&,&H90000000&,1,0,0,0,100,100,0,0,3,6,0,"
        "7,30,30,30,1\n\n[Events]\nFormat: Layer,Start,End,Style,Name,MarginL,MarginR,MarginV,"
        "Effect,Text\n"
    )
    rows = []
    for index, sample in enumerate(samples):
        begin = sample["t"] - start + offset
        finish = (samples[index + 1]["t"] - start + offset) if index + 1 < len(samples) else begin + 1
        if finish <= 0 or begin >= duration:
            continue
        rows.append(
            "Dialogue: 0,{},{},Hud,,0,0,0,,{}".format(
                ass_time(begin), ass_time(finish), hud_text(sample, max(begin, 0))
            )
        )
    return header + "\n".join(rows) + "\n"


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("recording")
    parser.add_argument("samples", help="JSONL from test-sampler.py")
    parser.add_argument("--offset", type=float, default=0.0, help="seconds to shift the HUD later")
    parser.add_argument("--output")
    parser.add_argument("--crf", type=int, default=26)
    args = parser.parse_args()
    recording = Path(args.recording)
    samples = [json.loads(line) for line in open(args.samples, encoding="utf-8") if line.strip()]
    samples.sort(key=lambda s: s["t"])
    if not samples:
        sys.exit("No samples")
    probe = subprocess.run(
        ["ffprobe", "-v", "error", "-show_entries", "format=duration", "-of", "csv=p=0", str(recording)],
        stdout=subprocess.PIPE, universal_newlines=True,
    )
    duration = float(probe.stdout.strip() or 0)
    ass = build_ass(samples, start_time(recording), args.offset, duration)
    output = Path(args.output) if args.output else recording.with_name(recording.stem + "--hud.mp4")
    with tempfile.NamedTemporaryFile("w", suffix=".ass", delete=False, dir="/tmp") as handle:
        handle.write(ass)
    subprocess.check_call([
        "ffmpeg", "-y", "-loglevel", "error", "-i", str(recording),
        "-vf", "ass={}".format(handle.name),
        "-c:v", "libx264", "-preset", "ultrafast", "-crf", str(args.crf),
        "-c:a", "copy", str(output),
    ])
    Path(handle.name).unlink()
    print(output)


if __name__ == "__main__":
    main()
