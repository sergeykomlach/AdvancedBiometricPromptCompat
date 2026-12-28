from contextlib import redirect_stdout
from io import StringIO
import os
from pathlib import Path
import unittest

import numpy as np

from duration_typing import attempts, extend, length_limits, report, single_trials
from feature_stability import BASE, variants
from statistical_typing import SHAPE, trial_scores
from trusted_typing import ProbeEvidence, compare, evidence_trials, paired_trials

LIMITS = {"both": .008, "personal": .006}
CAPS = {2: .005, 3: .004, 4: .003}


def evidence():
    # The first two 300-key probes shift in opposite directions.
    # Their average is an exact match. The third and fourth are dissimilar.
    probes = np.zeros((6, *SHAPE))
    for i, left in enumerate((180, 20, 0, 0, 100, 100)):
        probes[i, 0, :, :2] = [left, 200 - left]
    reference = (probes[:1] + probes[1:2]) / 2
    return ProbeEvidence(np.array([0, 0, 0, 0, 1, 2]),
                         np.array([[True, True, True, True, False, False]]),
                         probes, reference, BASE[None], np.array([.006]),
                         np.full((3, 1, 6), 7.),
                         np.array([[False, False, False, True, False, False]]), .006)


class DurationTest(unittest.TestCase):
    def test_boundaries_reset_for_every_writer_even_when_none_is_enrolled(self):
        writers = np.array([0, 0, 0, 0, 0, 0, 4, 4, 6, 9, 9, 9])
        starts, available = attempts(writers)
        np.testing.assert_array_equal(starts, [0, 4, 6, 8, 9])
        np.testing.assert_array_equal(available, [4, 4, 4, 3, 2, 1, 2, 1, 1, 3, 2, 1])
        with self.assertRaises(ValueError):
            attempts(np.array([0, 1, 0]))

    def test_success_is_retained_and_other_writers_never_supply_a_missing_tail(self):
        item = evidence()
        before = item.probes.copy()
        results = extend(item, CAPS)
        for n in (2, 3, 4):
            for matches in results[n].values():
                np.testing.assert_array_equal(matches, [[True, False, False, True, False, False]])
        np.testing.assert_array_equal(before, item.probes)
        self.assertFalse(item.baseline[0, 0])
        self.assertFalse(item.baseline[0, 4])

    def test_each_checkpoint_uses_all_and_only_its_own_prefix(self):
        for length in (3, 4):
            item = evidence()
            item.probes[:length] = item.reference
            # The positive offset is cancelled only by the last block.
            item.probes[0, 0, :, :2] = [200, 0]
            item.probes[length - 1, 0, :, :2] = [0, 200]
            results = extend(item, CAPS)
            for n in (2, 3, 4):
                self.assertEqual(n >= length, results[n]["calibrated"][0, 0])

    def test_missing_support_and_unapproved_reference_do_not_add_a_match(self):
        for fault in ("missing", "unapproved", "guard"):
            item = evidence()
            if fault == "missing":
                item.probes[0].fill(0)
                item.probes[1] = item.reference[0]
            elif fault == "unapproved":
                item.thresholds.fill(0)
            else:
                # Each block has a close reference, but no reference has mean D below 8.
                item.original[:, 0, :2] = [[7., 9.], [9., 7.], [8., 8.]]
            for methods in extend(item, CAPS).values():
                for matches in methods.values():
                    np.testing.assert_array_equal(item.baseline, matches)

    def test_cap_and_number_of_supporting_visits_are_independent(self):
        item = evidence()
        item.original[1:].fill(9.)
        result = extend(item, CAPS)[2]
        self.assertTrue(result["calibrated"][0, 0])
        self.assertFalse(result["two"][0, 0])
        item.probes[1, 0, :, :2] = [62, 138]
        result = extend(item, CAPS)[2]
        self.assertTrue(result["fixed"][0, 0])
        self.assertFalse(result["calibrated"][0, 0])
        item.thresholds.fill(.001)
        self.assertFalse(extend(item, CAPS)[2]["fixed"][0, 0])
        for bad in (0., np.nan, .01):
            with self.assertRaises(ValueError):
                extend(item, {**CAPS, 2: bad})

    def test_each_limit_uses_both_development_protocols_and_never_relaxes_the_ceiling(self):
        def protocol(other):
            writers = np.repeat([0, 1], 4)
            own = np.arange(2)[:, None] == writers
            refs = np.zeros((2, *SHAPE))
            refs[0, 0, :, :2] = [100, 100]
            refs[1, 0, :, :2] = [198, 2]
            probes = refs[writers]
            probes[4:, 0, :, :2] = [other, 200 - other]
            return ProbeEvidence(writers, own, probes, refs, np.stack([BASE, BASE]),
                                 np.full(2, .006), np.ones((1, 2, 8)), own.copy(), .006)

        expected = .8 * (1 - np.sqrt(.5 * .6) - np.sqrt(.5 * .4))
        for a, b in ((120, 150), (150, 120)):
            dev = {"usable within": protocol(a), "usable between": protocol(b)}
            for limit in length_limits(dev, .006).values():
                self.assertAlmostEqual(expected, limit)
            self.assertEqual({2: .001, 3: .001, 4: .001}, length_limits(dev, .001))
        dev["usable between"].probes.fill(0)
        with self.assertRaises(ValueError):
            length_limits(dev, .006)

    def test_missing_later_checkpoints_leave_last_decision_intact(self):
        item = evidence()
        item.writers[:] = [0, 0, 1, 1, 2, 3]
        item.own[0, 2:] = False
        item.baseline.fill(False)
        result = extend(item, CAPS)
        for n in (2, 3, 4):
            np.testing.assert_array_equal(result[n]["calibrated"],
                                          [[True, False, False, False, False, False]])

    def test_rolling_check_exposes_false_acceptances_hidden_by_disjoint_starts(self):
        item = evidence()
        item.writers[:] = [0, 0, 1, 1, 1, 1]
        item.own[0, 2:] = False
        item.baseline.fill(False)
        item.probes[2, 0, :, :2] = [200, 0]
        item.probes[3:, 0, :, :2] = [121, 79]
        result = extend(item, CAPS)[4]
        starts, _ = attempts(item.writers)
        # The first impostor block is dissimilar. Starting one block later exposes two errors.
        np.testing.assert_array_equal(result["fixed"][:, starts], [[True, False]])
        self.assertEqual(((1, 2, 1, 0, 1), 2, 0, False),
                         compare(item.own, item.baseline, result["fixed"]))
        self.assertEqual(((1, 0, 1, 0, 0), 0, 0, True),
                         compare(item.own, item.baseline, result["calibrated"]))

    def test_external_false_matches_are_reported_even_without_a_complete_genuine_attempt(self):
        item = evidence()
        item.writers[:] = [0, 0, 1, 1, 1, 1]
        item.own[0, 2:] = False
        item.baseline.fill(False)
        item.probes[2:] = item.reference
        output = StringIO()
        with redirect_stdout(output):
            report("Study", "between", item, CAPS)
        complete = output.getvalue().split("between complete")[1].split("between rolling")[0]
        self.assertIn("insufficient genuine attempts", complete)
        self.assertIn("lost-G 0 1 0 0 1 1 1 0 pass False", complete)

    def test_profile_with_no_long_genuine_probe_still_counts_for_far(self):
        own = np.array([[False, False, False], [True, False, False]])
        before = np.zeros_like(own)
        after = np.array([[False, True, False], [True, False, False]])
        counts, added, lost, passed = compare(own, before, after)
        self.assertEqual(((0, 1, 1, 0, 1), 1, 0, False), (counts, added, lost, passed))

    @unittest.skipUnless(os.environ.get("TYPING_STUDY_JAR"), "Set TYPING_STUDY_JAR")
    def test_jvm_agrees_at_300_and_never_enrolls_an_outsider(self):
        jar = Path(os.environ["TYPING_STUDY_JAR"])
        x = np.arange(50)
        data = []
        for owner in range(3):
            sessions = []
            for visit in range(4):
                blocks = []
                for i in range(36):
                    down = (140 + 40 * owner) * x + (x * 11 + i) % 27
                    up = down + 70 + (x * 17 + i * 3 + visit * 19) % 41
                    blocks.append(np.concatenate((down, up)))
                sessions.append(blocks)
            data.append(sessions)
        rows = [(w, v, block) for w in range(3) for v in (1, 2) for block in data[w][v - 1]]
        single = dict(single_trials(jar, rows, LIMITS))
        self.assertEqual(4, len(single))
        for name, own, _, original, seq, scores in trial_scores(jar, rows, stability=True):
            expected = variants(original, seq, scores, LIMITS)[1]["preserve"]
            np.testing.assert_array_equal(single[name].baseline, expected)
            np.testing.assert_array_equal(single[name].own, own)
        caps = length_limits(single, LIMITS["personal"])
        self.assertTrue(all(0. < caps[n] <= LIMITS["personal"] for n in (2, 3, 4)))
        extra = [row for row in rows if row[0] == 2]
        previous = list(paired_trials(jar, data[:2], LIMITS, extra=extra))
        current = list(evidence_trials(jar, data[:2], LIMITS, extra=extra))
        self.assertEqual(4, len(current))
        for old, new in zip(previous, current, strict=True):
            self.assertEqual(old[:2], new[:2])
            item = new[-1]
            np.testing.assert_array_equal(item.own, old[2])
            np.testing.assert_array_equal(item.baseline, old[4]["combined"])
            self.assertEqual((2, 18), item.own.shape)
            self.assertEqual(3, len(set(item.writers)))
            self.assertFalse(item.own[:, -6:].any())


if __name__ == "__main__":
    unittest.main()
