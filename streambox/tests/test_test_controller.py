import importlib.util
import http.client
import json
import os
import ssl
import subprocess
import tempfile
import threading
import time
import unittest
from pathlib import Path

SCRIPT = Path(__file__).resolve().parents[1] / "test-controller.py"
spec = importlib.util.spec_from_file_location("test_controller", str(SCRIPT))
controller = importlib.util.module_from_spec(spec)
spec.loader.exec_module(controller)


class CommandTest(unittest.TestCase):
    def command(self):
        return {
            "id": "test1",
            "session": "session1",
            "mode": "rist_private",
            "profile": "MAXIMUM_1080P60",
            "bitrate_kbps": 4000,
            "duration_seconds": 30,
            "expires_at": int(time.time()) + 60,
        }

    def test_allowed_bounded_test(self):
        self.assertTrue(controller.valid_command(self.command()))

    def test_rejects_expired_or_unbounded_tests(self):
        for field, value in (("expires_at", 1), ("duration_seconds", 301),
                             ("bitrate_kbps", 8001), ("mode", "other"),
                             ("profile", "other")):
            command = self.command()
            command[field] = value
            self.assertFalse(controller.valid_command(command), field)

    def test_bonded_and_other_profiles_allow_explicit_destination(self):
        command = self.command()
        command["mode"] = "srt_bonded"
        self.assertFalse(controller.valid_command(command))
        command["destination"] = "srt-bond://[2001:db8::1]:10010,10011/live"
        for profile in ("RELIABLE_720P30", "SMOOTH_720P60",
                        "QUALITY_1080P30", "MAXIMUM_1080P60"):
            command["profile"] = profile
            self.assertTrue(controller.valid_command(command))
        for destination in ("", "srt://host/with space", "x" * 1025):
            command["destination"] = destination
            self.assertFalse(controller.valid_command(command))

    def test_offline_grace_is_explicit_and_bounded(self):
        command = self.command()
        self.assertTrue(controller.valid_command(command))
        command["offline_grace_seconds"] = 30
        self.assertTrue(controller.valid_command(command))
        for value in (14, 31, 121, True, "30"):
            command["offline_grace_seconds"] = value
            self.assertFalse(controller.valid_command(command))
        command["duration_seconds"] = 180
        command["offline_grace_seconds"] = 120
        self.assertTrue(controller.valid_command(command))

    def test_custom_destination_cannot_silently_discard_tuning(self):
        command = self.command()
        command["mode"] = "rist_multipath"
        command["destination"] = "rist://example.test:11000"
        command["rist_rtt_drop_ms"] = 1000
        self.assertFalse(controller.valid_command(command))

    def test_fps_limiter_override_must_be_boolean(self):
        command = self.command()
        command["limit_fps"] = False
        self.assertTrue(controller.valid_command(command))
        command["limit_fps"] = "false"
        self.assertFalse(controller.valid_command(command))

    def test_stop_does_not_require_a_profile(self):
        self.assertTrue(controller.valid_command({
            "id": "stop",
            "session": "session1",
            "mode": "stop",
            "expires_at": int(time.time()) + 60,
        }))

    def test_configure_requires_known_transport_and_destination(self):
        command = {
            "id": "configure",
            "session": "session1",
            "mode": "configure",
            "transport": "srt_bonded",
            "destination": "srt-bond://[2001:db8::1]:10010,10011/live",
            "expires_at": int(time.time()) + 60,
        }
        self.assertTrue(controller.valid_command(command))
        command["transport"] = "unknown"
        self.assertFalse(controller.valid_command(command))
        command["transport"] = "srt_public"
        command["destination"] = "bad destination"
        self.assertFalse(controller.valid_command(command))

    def test_source_and_torch_commands_are_explicit(self):
        command = {"id": "test1", "session": "session1",
                   "expires_at": int(time.time()) + 60,
                   "mode": "source", "source": "test_video"}
        self.assertTrue(controller.valid_command(command))
        command["source"] = "content://some-file"
        self.assertFalse(controller.valid_command(command))
        command.update(mode="torch", enabled=True)
        self.assertTrue(controller.valid_command(command))
        command["enabled"] = "true"
        self.assertFalse(controller.valid_command(command))

    def test_adaptive_is_restricted_to_rist_and_srtla_tests(self):
        command = self.command()
        command["adaptive"] = True
        self.assertTrue(controller.valid_command(command))
        command["mode"] = "srt_public"
        self.assertFalse(controller.valid_command(command))
        command["mode"] = "rist_private"
        command["adaptive"] = "true"
        self.assertFalse(controller.valid_command(command))

    def test_wifi_and_multipath_allow_opt_in_adaptation(self):
        for mode in ("rist_wifi", "rist_multipath", "srtla_wifi", "srtla_sim",
                     "srtla_multipath"):
            command = self.command()
            command["mode"] = mode
            self.assertTrue(controller.valid_command(command))
            command["adaptive"] = True
            self.assertTrue(controller.valid_command(command))

    def test_bitrate_command_is_bounded(self):
        command = self.command()
        command["mode"] = "bitrate"
        command.pop("profile")
        command.pop("duration_seconds")
        self.assertTrue(controller.valid_command(command))
        for value in (999, 8001, True):
            command["bitrate_kbps"] = value
            self.assertFalse(controller.valid_command(command))

    def test_transport_tuning_is_bounded_and_mode_specific(self):
        command = self.command()
        command["mode"] = "rist_multipath"
        command["rist_rtt_drop_ms"] = 1000
        self.assertTrue(controller.valid_command(command))
        for value in (199, 5001, True, "1000"):
            command["rist_rtt_drop_ms"] = value
            self.assertFalse(controller.valid_command(command))
        command["rist_rtt_drop_ms"] = 1000
        command["mode"] = "rist_wifi"
        self.assertFalse(controller.valid_command(command))
        del command["rist_rtt_drop_ms"]
        command["mode"] = "srtla_multipath"
        command["srtla_latency_ms"] = 2000
        self.assertTrue(controller.valid_command(command))
        for value in (119, 5001, True, "2000"):
            command["srtla_latency_ms"] = value
            self.assertFalse(controller.valid_command(command))
        command["srtla_latency_ms"] = 2000
        command["mode"] = "rist_multipath"
        self.assertFalse(controller.valid_command(command))

    def test_status_files_are_private(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "status.json"
            controller.write_json(path, {"ok": True})
            self.assertEqual(os.stat(str(path)).st_mode & 0o777, 0o600)
            self.assertEqual(path.read_text(encoding="utf-8"), '{"ok": true}')


class ProtocolTest(unittest.TestCase):
    def test_tls_pairing_status_and_single_delivery(self):
        with tempfile.TemporaryDirectory() as directory:
            home = Path(directory)
            (home / "token").write_text("test-secret", encoding="utf-8")
            subprocess.check_call(
                ["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes",
                 "-keyout", str(home / "key.pem"), "-out", str(home / "cert.pem"),
                 "-days", "1", "-subj", "/CN=localhost"],
                stdout=subprocess.DEVNULL,
                stderr=subprocess.DEVNULL,
            )
            previous_home = controller.HOME
            controller.HOME = home
            server = controller.HTTPServer(("127.0.0.1", 0), controller.Handler)
            tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
            tls.load_cert_chain(str(home / "cert.pem"), str(home / "key.pem"))
            server.socket = tls.wrap_socket(server.socket, server_side=True)
            thread = threading.Thread(target=server.serve_forever)
            thread.start()
            try:
                context = ssl.create_default_context(cafile=str(home / "cert.pem"))

                def request(method, path, token, body=None):
                    conn = http.client.HTTPSConnection("localhost", server.server_port, context=context)
                    conn.request(method, path, body=body, headers={"Authorization": "Bearer " + token})
                    response = conn.getresponse()
                    result = response.status, json.loads(response.read().decode("utf-8"))
                    conn.close()
                    return result

                self.assertEqual(request("GET", "/v1/next", "wrong")[0], 403)
                self.assertEqual(request("POST", "/v1/status", "test-secret",
                                         '{"session":"session1"}')[0], 200)
                command = CommandTest().command()
                controller.write_json(home / "command.json", command)
                self.assertEqual(request("GET", "/v1/next", "test-secret")[1]["command"], command)
                self.assertIsNone(request("GET", "/v1/next", "test-secret")[1]["command"])
                self.assertEqual(json.loads((home / "status.json").read_text())["session"], "session1")
            finally:
                server.shutdown()
                thread.join()
                server.server_close()
                controller.HOME = previous_home


if __name__ == "__main__":
    unittest.main()
