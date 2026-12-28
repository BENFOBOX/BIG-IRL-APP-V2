import importlib.util
import unittest
from pathlib import Path

SCRIPT = Path(__file__).resolve().parents[1] / "analyze-frame-timing.py"
spec = importlib.util.spec_from_file_location("analyze_frame_timing", str(SCRIPT))
analyzer = importlib.util.module_from_spec(spec)
spec.loader.exec_module(analyzer)


class FrameTimingTest(unittest.TestCase):
    def test_counts_gaps_and_non_monotonic_timestamps(self):
        result = analyzer.frame_timing(
            ["0.000\n", "0.017\n", "0.083\n", "0.083\n", "N/A\n"], 60,
        )
        self.assertEqual(result["frames_with_timestamp"], 4)
        self.assertEqual(result["timestamp_gap_count"], 1)
        self.assertEqual(result["max_timestamp_gap_ms"], 66.0)
        self.assertEqual(result["non_monotonic_timestamps"], 1)
        self.assertEqual(result["missing_or_invalid_timestamps"], 1)

    def test_no_rate_without_two_distinct_timestamps(self):
        self.assertIsNone(analyzer.frame_timing(["2.0\n"], 60)["observed_fps"])
        self.assertIsNone(analyzer.frame_timing([], 60)["observed_fps"])

    def test_detects_alternating_intervals_without_claiming_frame_loss(self):
        result = analyzer.frame_timing(["0", "0.062", "0.067", "0.129"], 30)
        self.assertEqual(result["timestamp_gap_count"], 2)
        self.assertEqual(result["short_interval_count"], 1)
        self.assertEqual(result["valid_adjacent_interval_pairs"], 2)
        self.assertEqual(result["alternating_short_long_pairs"], 2)
        self.assertEqual(result["alternating_pairs_near_two_target_frames"], 2)

    def test_discontinuities_break_interval_pairs(self):
        result = analyzer.frame_timing(
            ["0", "0.062", "N/A", "0.067", "0.067", "0.129"], 30,
        )
        self.assertEqual(result["short_interval_count"], 1)
        self.assertEqual(result["valid_adjacent_interval_pairs"], 0)
        self.assertEqual(result["alternating_short_long_pairs"], 0)

    def test_rejects_invalid_expected_rate(self):
        for fps in (0, -1, float("nan"), float("inf")):
            with self.assertRaises(ValueError):
                analyzer.frame_timing([], fps)
