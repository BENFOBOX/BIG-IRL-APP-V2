import importlib.util
import unittest
from pathlib import Path


SCRIPT = Path(__file__).resolve().parents[1] / "patch-recordings-list.py"
SPEC = importlib.util.spec_from_file_location("patch_recordings_list", SCRIPT)
MODULE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MODULE)

SOURCE = '''PAGE = """              • ${item.duration}
              • ${item.video}
"""
def listing(self, recording_path):
                    duration, video = self.probe(recording_path)
                    return duration, video
'''


class PatchRecordingsListTest(unittest.TestCase):
    def test_listing_does_not_probe_or_show_missing_metadata(self):
        result = MODULE.patch(SOURCE)
        self.assertNotIn("self.probe(recording_path)", result)
        self.assertNotIn("${item.duration}", result)
        self.assertIn('duration, video = "Not calculated", "Not calculated"', result)

    def test_rejects_unexpected_or_already_patched_source(self):
        with self.assertRaises(ValueError):
            MODULE.patch("pass\n")
        with self.assertRaises(ValueError):
            MODULE.patch(MODULE.patch(SOURCE))


if __name__ == "__main__":
    unittest.main()
