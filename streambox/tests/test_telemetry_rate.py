import ast
import unittest
from pathlib import Path

script = (Path(__file__).resolve().parents[1] / "install-telemetry-api.sh").read_text()
embedded_python = script.split("<<'PY'\n", 1)[1].split("\nPY\n", 1)[0]
module = ast.parse(embedded_python)
rate_class = next(node for node in module.body if isinstance(node, ast.ClassDef) and node.name == "RecordingRate")
namespace = {}
exec(compile(ast.Module(body=[rate_class], type_ignores=[]), "<telemetry-rate>", "exec"), namespace)
RecordingRate = namespace["RecordingRate"]


class RecordingRateTest(unittest.TestCase):
    def test_multiple_callers_do_not_reset_the_sampling_window(self):
        rate = RecordingRate()
        self.assertEqual(0, rate.sample("stream.ts", 0, 0))
        self.assertEqual(0, rate.sample("stream.ts", 500_000, 1))
        self.assertEqual(4000, rate.sample("stream.ts", 1_000_000, 2))
        self.assertEqual(4000, rate.sample("stream.ts", 1_000_000, 2.1))
        self.assertEqual(0, rate.sample("stream.ts", 1_000_000, 4))

    def test_file_changes_and_truncation_clear_old_rate(self):
        rate = RecordingRate()
        rate.sample("a.ts", 0, 0)
        self.assertEqual(4000, rate.sample("a.ts", 1_000_000, 2))
        self.assertEqual(0, rate.sample("b.ts", 0, 3))
        self.assertEqual(4000, rate.sample("b.ts", 1_000_000, 5))
        self.assertEqual(0, rate.sample("b.ts", 0, 6))


if __name__ == "__main__":
    unittest.main()
