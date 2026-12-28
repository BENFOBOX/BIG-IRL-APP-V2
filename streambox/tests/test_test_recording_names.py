import importlib.util
import re
import tempfile
import unittest
from pathlib import Path
from unittest import mock


ROOT = Path(__file__).resolve().parents[1]


def load(name, filename):
    spec = importlib.util.spec_from_file_location(name, ROOT / filename)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


PATCH = load("recording_name_patch", "patch-recordings-test-names.py")
NAMER = load("test_recording_namer", "name-test-recording.py")


class RecordingNamesTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.path = Path(self.tmp.name) / "bigirl-rist-2026-12-28_12-00-00.ts"
        self.path.write_bytes(b"recording")
        self.root = mock.patch.object(NAMER.os, "geteuid", return_value=0)
        self.root.start()
        self.addCleanup(self.root.stop)
        self.fuser = mock.patch.object(NAMER.subprocess, "run")
        self.fuser_mock = self.fuser.start()
        self.fuser_mock.return_value.returncode = 1
        self.fuser_mock.return_value.stderr = b""
        self.addCleanup(self.fuser.stop)

    def test_confirmed_test_settings_appear_in_filename_accepted_by_manager(self):
        result = NAMER.name_recording(self.path, "rist", "wifi-sim", "720p30", 3500, True)
        self.assertEqual(result.name, "bigirl-rist-2026-12-28_12-00-00"
                         "--rist-wifi-sim--target720p30--start3500kbps--adaptive.ts")
        self.assertEqual(result.read_bytes(), b"recording")
        self.assertFalse(self.path.exists())
        self.assertIsNotNone(re.fullmatch(PATCH.NEW_TS, result.name))
        self.assertIsNotNone(re.fullmatch(PATCH.NEW_MP4, result.stem + ".mp4"))
        self.assertIsNotNone(re.fullmatch(PATCH.NEW_TS, self.path.name))

    def test_refuses_open_or_mismatched_recording(self):
        self.fuser_mock.return_value.returncode = 0
        with self.assertRaises(ValueError):
            NAMER.name_recording(self.path, "rist", "wifi", "720p30", 3500, False)
        with self.assertRaises(ValueError):
            NAMER.name_recording(self.path, "srtla", "sim", "720p30", 3500, False)
        self.assertTrue(self.path.exists())

    def test_direct_srt_recording_is_labelled_and_accepted(self):
        path = self.path.with_name("bigirl-2026-12-28_11-44-44.ts")
        path.write_bytes(b"recording")
        result = NAMER.name_recording(path, "srt", "wifi", "720p30", 3500, False)
        self.assertIn("--srt-wifi--target720p30--start3500kbps--fixed.ts", result.name)
        self.assertIsNotNone(re.fullmatch(PATCH.NEW_TS, result.name))
        self.assertIsNotNone(re.fullmatch(PATCH.NEW_MP4, result.stem + ".mp4"))
        self.assertEqual(result.read_bytes(), b"recording")

    def test_patches_existing_label_support_without_removing_it(self):
        source = 'ts = r"{}"\nmp4 = r"{}"\n'.format(PATCH.PREVIOUS_TS, PATCH.PREVIOUS_MP4)
        patched = PATCH.patch(source)
        self.assertIn(PATCH.NEW_TS, patched)
        self.assertIn(PATCH.NEW_MP4, patched)
        self.assertIsNotNone(re.fullmatch(
            PATCH.NEW_TS, "bigirl-rist-2026--rist-sim--target720p30--start3500kbps--fixed.ts"))

    def test_refuses_to_overwrite_an_existing_labelled_recording(self):
        target = self.path.with_name(self.path.stem +
                                     "--rist-wifi--target720p30--start3500kbps--fixed.ts")
        target.write_bytes(b"existing")
        with self.assertRaises(FileExistsError):
            NAMER.name_recording(self.path, "rist", "wifi", "720p30", 3500, False)
        self.assertEqual(target.read_bytes(), b"existing")
        self.assertTrue(self.path.exists())

    def test_guard_rejects_unknown_or_already_patched_manager(self):
        source = 'ts = r"{}"\nmp4 = r"{}"\n'.format(PATCH.OLD_TS, PATCH.OLD_MP4)
        patched = PATCH.patch(source)
        with self.assertRaises(ValueError):
            PATCH.patch(patched)
        with self.assertRaises(ValueError):
            PATCH.patch("pass\n")


if __name__ == "__main__":
    unittest.main()
