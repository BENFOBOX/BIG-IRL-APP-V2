import importlib.util
import unittest
from pathlib import Path

root = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location("patch_telemetry_rate", str(root / "patch-telemetry-rate.py"))
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)
installer = (root / "install-telemetry-api.sh").read_text()


class PatchTest(unittest.TestCase):
    def test_patch_preserves_session_and_other_handlers(self):
        source = """import time
def snapshot():
    global last_path, last_size, last_time, rate_samples
    path = newest_recording()
    size = 0
    elapsed = time.time() - last_time
    received_kbps = size - last_size if path == last_path else 0
    last_time = time.time()
    rate_samples = [received_kbps]
    width, height, fps = probe(path)
    return {"received_kbps": received_kbps, "session": read_session_state()}

def preserve_recorder_controls():
    return "unchanged"
"""
        patched = module.patch(source, installer)
        self.assertIn("recording_rate.sample(path, size, time.monotonic())", patched)
        self.assertIn('"session": read_session_state()', patched)
        self.assertIn('return "unchanged"', patched)
        with self.assertRaises(ValueError):
            module.patch(patched, installer)

    def test_rejects_unknown_snapshot(self):
        with self.assertRaises(ValueError):
            module.patch("import time\ndef snapshot():\n    return {}\n", installer)


if __name__ == "__main__":
    unittest.main()
