"""Opt-in SRTLA media test; run only in an isolated network namespace.

Requires a receiver on IPv4 loopback ports 10013 and 19003, IPv6 ::1 and ::2,
and BIGIRL_E2E_SENDER and BIGIRL_E2E_INPUT paths.
"""

import http.client
import importlib.util
import json
import os
import re
import subprocess
import tempfile
import threading
import time
import unittest
from pathlib import Path

SCRIPT = Path(__file__).resolve().parents[1] / "srtla-ipv6-test-bridge.py"
spec = importlib.util.spec_from_file_location("srtla_bridge_e2e", str(SCRIPT))
bridge_module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(bridge_module)


@unittest.skipUnless(os.environ.get("BIGIRL_E2E_SENDER") and os.environ.get("BIGIRL_E2E_INPUT"),
                     "requires isolated receiver, test sender and source recording")
class SrtlaMediaTest(unittest.TestCase):
    def test_two_link_media_delivery(self):
        self.run_media_test(False)

    @unittest.skipUnless(os.environ.get("BIGIRL_E2E_FAILOVER") == "1",
                         "requires explicit isolated-network failover test")
    def test_two_link_failover(self):
        if os.stat("/proc/self/ns/net").st_ino == os.stat("/proc/1/ns/net").st_ino:
            self.fail("Refusing to remove an address in the host network namespace")
        self.run_media_test(True)

    def run_media_test(self, failover):
        processes = []
        logs = []
        output_file = None
        removed_address = False
        bridge = bridge_module.Bridge(("::1", 0), ("127.0.0.1", 10013))
        stop = threading.Event()

        def pump():
            while not stop.is_set():
                bridge.run_once(0.01)

        thread = threading.Thread(target=pump)
        thread.start()
        try:
            with tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                ips = root / "ips"
                ips.write_text("::1\n::2\n", encoding="utf-8")
                output = root / "received.ts"
                output_file = output.open("wb")

                def start(command, stdout=None):
                    log = tempfile.TemporaryFile(mode="w+")
                    logs.append(log)
                    process = subprocess.Popen(command, stdin=subprocess.DEVNULL,
                                               stdout=stdout or log, stderr=log)
                    processes.append(process)
                    return process

                receiver = start(["/usr/local/bin/srt-live-transmit", "-q", "-a:no",
                                  "srt://127.0.0.1:19003?mode=listener", "file://con"],
                                 stdout=output_file)
                sender = start([os.environ["BIGIRL_E2E_SENDER"], "--listen-addr", "127.0.0.1",
                                "--metrics-bind", "127.0.0.1:19004", "19000", "::1",
                                str(bridge.listener.getsockname()[1]), str(ips)])
                time.sleep(2)
                transmitter = start(["/usr/local/bin/srt-live-transmit", "-q", "-a:no",
                                     "udp://127.0.0.1:19002",
                                     "srt://127.0.0.1:19000?mode=caller"])
                time.sleep(1)
                ffmpeg = start(["/usr/bin/ffmpeg", "-hide_banner", "-loglevel", "error",
                                "-re", "-i", os.environ["BIGIRL_E2E_INPUT"],
                                "-t", "25" if failover else "12",
                                "-map", "0:v:0", "-map", "0:a?", "-c", "copy",
                                "-f", "mpegts", "udp://127.0.0.1:19002?pkt_size=1316"])

                def read_metrics():
                    connection = http.client.HTTPConnection("127.0.0.1", 19004, timeout=2)
                    try:
                        connection.request("GET", "/metrics")
                        return connection.getresponse().read().decode("utf-8")
                    finally:
                        connection.close()

                def packet_count(snapshot, ip):
                    pattern = (r'srtla_send_link_data_packets_queued_total\{ip="'
                               + re.escape(ip) + r'"\} (\d+)')
                    match = re.search(pattern, snapshot)
                    self.assertIsNotNone(match, snapshot)
                    return int(match.group(1))

                time.sleep(6 if failover else 9)
                metrics = read_metrics()
                if failover:
                    self.assertIn("srtla_send_active_links 2", metrics)
                    before_outage = packet_count(metrics, "::1")
                    subprocess.check_call(["/sbin/ip", "-6", "addr", "del", "::2/128", "dev", "lo"])
                    removed_address = True
                    time.sleep(6)
                    during_outage = read_metrics()
                    self.assertIn('srtla_send_link_up{ip="::1"} 1', during_outage)
                    self.assertGreater(packet_count(during_outage, "::1"), before_outage)
                    subprocess.check_call(["/sbin/ip", "-6", "addr", "add", "::2/128", "dev", "lo"])
                    removed_address = False
                    time.sleep(7)
                    after_recovery = read_metrics()
                    self.assertIn("srtla_send_active_links 2", after_recovery)
                    self.assertGreater(packet_count(after_recovery, "::2"), 0)
                self.assertEqual(ffmpeg.wait(timeout=15), 0)
                time.sleep(2)
                for process in (transmitter, receiver):
                    process.terminate()
                    process.wait(timeout=5)
                output_file.close()
                probe = subprocess.check_output([
                    "/usr/bin/ffprobe", "-v", "error", "-count_frames", "-select_streams", "v:0",
                    "-show_entries", "stream=codec_name,width,height,nb_read_frames",
                    "-of", "json", str(output),
                ], universal_newlines=True)
                streams = json.loads(probe)["streams"]
                self.assertEqual((streams[0]["codec_name"], streams[0]["width"],
                                  streams[0]["height"]), ("h264", 1920, 1080))
                frames = int(streams[0]["nb_read_frames"])
                self.assertGreater(frames, 1400 if failover else 650)
                packets = {}
                for ip in ("::1", "::2"):
                    packets[ip] = packet_count(metrics, ip)
                    self.assertGreater(packets[ip], 0, metrics)
                if not failover:
                    self.assertEqual(bridge.dropped, 0)
                timing = subprocess.check_output([
                    "/usr/bin/python3", str(SCRIPT.parent / "analyze-frame-timing.py"),
                    str(output), "--fps", "60",
                ], universal_newlines=True)
                print("Received frames: {}; packets per link: {}; bridge drops: {}; timing: {}".format(
                    frames, packets, bridge.dropped, timing.strip()))
        except Exception:
            for log in logs:
                log.flush()
                log.seek(0)
                print(log.read()[-4000:])
            raise
        finally:
            if removed_address:
                subprocess.call(["/sbin/ip", "-6", "addr", "add", "::2/128", "dev", "lo"])
            for process in reversed(processes):
                if process.poll() is None:
                    process.terminate()
                    try:
                        process.wait(timeout=3)
                    except subprocess.TimeoutExpired:
                        process.kill()
                        process.wait()
            stop.set()
            thread.join()
            bridge.close()
            if output_file is not None:
                output_file.close()
            for log in logs:
                log.close()
