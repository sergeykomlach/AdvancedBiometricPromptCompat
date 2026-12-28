import io
import unittest
from contextlib import redirect_stdout
from pathlib import Path
from unittest.mock import patch

import evaluate
import keyboard_study as study


class KeyboardStudyTest(unittest.TestCase):
    def test_keyrecs_reads_single_holds_and_press_intervals_but_no_identity(self):
        columns = ["DU.a.a", "DD.a.b", "DU.a.b", "UD.a.b", "UU.a.b"] * 9 + ["DU.b.b", "total time"]
        header = "participant,session,repetition," + ",".join(columns)
        values = ["0.065", "0.155", "0.215", "0.090", "0.15"] * 9 + ["0.070", "1.465"]
        csv = header + "\nexample,2,11," + ",".join(values)
        with patch.object(study, "checked", return_value=csv.encode()):
            row, = study.keyrecs_sessions(Path("synthetic.csv"))
        expected = [i * 155 for i in range(10)] + [65 + i * 155 for i in range(9)] + [1465]
        self.assertEqual(("example", 2, 11, expected), row)
        self.assertEqual("0 2 " + " ".join(map(str, expected)) + "\n", study.encode([row]))

    def test_invalid_header_and_duplicate_trial_stop_the_study(self):
        with patch.object(study, "checked", return_value=b"participant,session,other\n"):
            with self.assertRaises(ValueError):
                list(study.keyrecs_sessions(Path("synthetic.csv")))
        with self.assertRaises(ValueError):
            study.encode([("a", 1, 5, [1]), ("a", 1, 5, [2])])

    def test_order_is_chronological_and_session_one_never_becomes_a_probe(self):
        lines = ["header"]
        for session, repetition in [(2, 1), (1, 11), (1, 2), (1, 3), (1, 1)]:
            lines.append(f"s003,{session},{repetition}," + ",".join(["0.05", "0.12", "0.07"] * 10))
        with patch.object(evaluate, "checked", return_value="\n".join(lines).encode()):
            roles = [role for _, role, _ in evaluate.cmu(None)]
            rows = list(evaluate.cmu_sessions(None))
        self.assertEqual(["genuine", "reference", "reference", "reference"], roles)
        self.assertEqual("0 1 2\n0 1 3\n0 1 11\n0 2 1\n",
                         study.encode((i, s, r, [r]) for i, s, r, _ in rows[:-1]))

    def test_incomplete_or_ambiguous_reports_fail_closed(self):
        lines = [f"skip {i} 0" for i in range(1, 99)]
        lines += ["trial 0 extended 100 6 10", "errors extended 0 0", "screening " + "1" * 9894]
        report = "\n".join(lines)
        _, _, trials, _ = study.parse_report(report, "keyrecs")
        self.assertEqual({"0": (100, 6, 10)}, trials["extended"])
        for malformed in (report[:-1], report + "\n" + lines[-3], report.replace("100 6", "5 6"),
                          report.replace("skip 1 0\n", "")):
            with self.assertRaises(ValueError):
                study.parse_report(malformed, "keyrecs")

    def test_identical_totals_cannot_hide_different_screened_probes(self):
        with patch("sys.argv", ["study", "new.jar", "keyrecs", "unused", "--baseline", "old.jar"]), \
                patch.object(study, "keyrecs_sessions", return_value=[]), \
                patch.object(study, "run", side_effect=[("10", {}, {}, {}), ("01", {}, {}, {})]):
            with self.assertRaisesRegex(ValueError, "populations"):
                study.main()

    def test_pooled_improvement_cannot_hide_one_owner_or_changed_denominators(self):
        before = {"a": (20, 12, 3), "b": (20, 5, 0)}
        with redirect_stdout(io.StringIO()):
            self.assertTrue(study.compare("ok", before, dict(before, b=(20, 6, 0))))
            self.assertFalse(study.compare("far", before, {"a": (20, 13, 0), "b": (20, 6, 1)}))
            self.assertFalse(study.compare("frr", before, {"a": (20, 15, 0), "b": (20, 4, 0)}))
            for after in ({"a": before["a"]}, dict(before, b=(19, 6, 0))):
                with self.assertRaises(ValueError):
                    study.compare("invalid", before, after)


if __name__ == "__main__":
    unittest.main()
