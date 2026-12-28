import io
import os
from pathlib import Path
import sys
import unittest

import numpy as np

from aalto_typing import comparison, fragments
from multisession_typing import evaluate, pause_limit, read_laser, replay, screen_blocks, visits
from siamese_typing import read_study


def series(seed=0, step=150):
    x = np.arange(50)
    down = step * x + (seed + 7 * x) % 19
    return np.column_stack((down, down + 70 + (11 * x + seed) % 43))


class LaserTest(unittest.TestCase):
    def test_screen_tails_never_link_or_consume_the_inter_screen_delay(self):
        holds, intervals = [], []
        for index in range(1, 105):
            prefix = [b"3" if index <= 53 else b"4", str(index).encode()]
            holds.append([*prefix, b"x", b".080"])
            if index < 104:
                intervals.append([*prefix, b"x", b"x", b"30" if index == 53 else b".125"])
        blocks = list(screen_blocks(holds, intervals))
        self.assertEqual(2, len(blocks))
        for block in blocks:
            self.assertEqual(list(range(0, 6250, 125)) + list(range(80, 6330, 125)), block)
        intervals[52][3] = b"y"
        with self.assertRaises(ValueError):
            list(screen_blocks(holds, intervals))
        with self.assertRaises(ValueError):
            list(screen_blocks(holds, intervals[:-1]))

    def test_zip_is_pinned_before_parsing(self):
        with self.assertRaisesRegex(ValueError, "CMU"):
            read_laser(io.BytesIO(b"not the study"))

    def test_session_pairing_uses_task_and_order(self):
        records = [{4: ("Free", [44]), 1: ("Trans", [11]),
                    3: ("Trans", [33]), 2: ("Free", [22])}]
        self.assertEqual([(0, 1, 22), (0, 2, 44)], list(visits(records, "Free")))
        self.assertEqual([(0, 1, 11), (0, 2, 33)], list(visits(records, "Trans")))
        records[0][2] = ("Trans", [22])
        with self.assertRaises(ValueError):
            list(visits(records, "Free"))


class MultiSessionTest(unittest.TestCase):
    def test_public_replay_per_owner_regression(self):
        source = os.environ.get("CMU_LASER_ZIP")
        jars = os.environ.get("SIAMESE_STUDY_JARS")
        if not source or not jars:
            self.skipTest("Provide CMU_LASER_ZIP and SIAMESE_STUDY_JARS for public replay")
        if source == "-":
            records = read_laser(sys.stdin.buffer)
        else:
            with Path(source).open("rb") as stream:
                records = read_laser(stream)
        jar, jar60 = map(Path, jars.split(os.pathsep))
        for task, blocks, expected in (
                ("Free", 1665, {"usable between": (122, 0), "uninterrupted between": (100, 0)}),
                ("Trans", 1190, {"usable between": (90, 1), "uninterrupted between": (82, 1)})):
            rows = list(visits(records, task))
            self.assertEqual(blocks, len(rows))
            print(task, "blocks", len(rows), flush=True)
            report = evaluate(rows, jar, jar60)
            self.assertEqual(set(expected), set(report))
            for name, (fr, fa) in expected.items():
                results = report[name]
                gain = int(task == "Free")
                self.assertEqual(((fr - gain, fa, gain, 0, 0), bool(gain)), results["union"])
                for method in ("original", "fixed", "adaptive", "confirmed"):
                    self.assertEqual(((fr, fa, 0, 0, 0), False), results[method])

    def test_adaptation_uses_the_median_and_both_bounds(self):
        self.assertEqual(750, pause_limit([series(step=70)]))
        self.assertEqual(2500, pause_limit([series(step=520)]))
        p = series()
        p[:, 0] = np.arange(50) * 160
        p[:, 1] = p[:, 0] + 80
        p[20:] += 8000
        self.assertEqual(960, pause_limit([p]))

    def test_overlap_and_inclusive_boundary(self):
        p = series()
        p[12, 1] = p[13, 1] + 80
        p[14:] += p[12, 1] + 999 - p[14, 0]
        self.assertEqual([(0, 50)], fragments(p, 1000))
        p[14:] += 1
        self.assertEqual([(0, 14), (14, 50)], fragments(p, 1000))
        self.assertRaises(ValueError, fragments, p, 0)

    def test_lower_pooled_far_cannot_hide_a_regression(self):
        own = np.eye(3, dtype=bool)
        control = np.array([[1, 2], [1, 0], [0, 0]])
        matches = own.copy()
        matches[1, 0] = True
        counts, passed = comparison(matches, own, control)
        self.assertEqual((0, 1, 2, 0, 1), counts)
        self.assertFalse(passed)
        self.assertTrue(comparison(own, own, control)[1])
        self.assertFalse(comparison(own, own, np.zeros_like(control))[1])

    def test_paired_replay_uses_real_jvm_and_no_probe_replacement(self):
        jars = os.environ.get("SIAMESE_STUDY_JARS")
        if not jars:
            self.skipTest("Set SIAMESE_STUDY_JARS for JVM checks")
        jar, jar60 = map(Path, jars.split(os.pathsep))
        rows = []
        for owner in range(3):
            for visit in (1, 2):
                for i in range(18):
                    p = series(41 * owner + 19 * visit + i)
                    if visit == 1 and i < (1, 7, 0)[owner]:
                        p[21:] += 3000
                    if visit == 2 and i < 4:
                        p[10:] += 3000
                    rows.append((owner, visit, p.T.flatten()))
        base = read_study(jar, rows, 30, scores=True)
        name = "usable between"
        refs, probes, own, _ = base.protocols[name]
        seq, mask, enrolled, changed = replay(jar, rows, base, name, adaptive=True)
        self.assertEqual(2, enrolled)
        self.assertEqual(1, changed)
        self.assertEqual(own.shape, seq.shape)
        self.assertFalse(mask[1].any())
        self.assertFalse(mask[:, ::3].any())
        self.assertTrue(mask[0, 1])
        self.assertEqual(list(range(12)), refs[0].tolist())
        self.assertEqual(list(range(18, 24)), probes[0].tolist())
        report = evaluate(rows, jar, jar60)
        self.assertEqual({"usable between", "uninterrupted between"}, set(report))
        for result in report.values():
            for method in ("union", "adaptive", "confirmed"):
                self.assertEqual(0, result[method][0][3])
            # One extra owner gains false matches in this synthetic cohort.
            self.assertEqual(1, result["adaptive"][0][4])
            self.assertFalse(result["adaptive"][1])
            self.assertEqual(0, result["confirmed"][0][4])


if __name__ == "__main__":
    unittest.main()
