import importlib.util
import pathlib
import tempfile
import unittest
from unittest import mock

SCRIPT = pathlib.Path(__file__).resolve().parents[1] / "rist-session-recorder.py"
SPEC = importlib.util.spec_from_file_location("rist_session_recorder", str(SCRIPT))
recorder = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(recorder)


class IdleTimeoutTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        for name, value in (
            ("RECORDING_DIR", directory.name),
            ("STATE_FILE", directory.name + "/state.json"),
            ("session_active", False),
            ("session_started_at", None),
            ("last_media_at", None),
        ):
            patcher = mock.patch.object(recorder, name, value)
            patcher.start()
            self.addCleanup(patcher.stop)

    def test_session_survives_short_gap_and_ends_after_idle_timeout(self):
        recorder.start_session()
        recorder.open_recording()
        recorder.last_media_at = recorder.session_started_at + 10
        deadline = recorder.last_media_at + recorder.IDLE_TIMEOUT_SECONDS

        recorder.expire_idle_session(deadline - 1)
        self.assertTrue(recorder.session_active)
        self.assertIsNotNone(recorder.recording_file)

        recorder.expire_idle_session(deadline)
        self.assertFalse(recorder.session_active)
        self.assertIsNone(recorder.recording_file)

    def test_media_from_an_earlier_session_does_not_expire_a_new_one(self):
        recorder.last_media_at = 1.0
        recorder.start_session()

        recorder.expire_idle_session(recorder.session_started_at + 1)

        self.assertTrue(recorder.session_active)


if __name__ == "__main__":
    unittest.main()
