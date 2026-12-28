import os
from pathlib import Path
import unittest

import numpy as np

from aalto_typing import comparison
from statistical_typing import (accumulate, decisions, distances, histogram,
                                timing_counts, trial_scores)


def runs(length, speed=150, hold=70):
    down = np.arange(length) * speed
    return np.column_stack((down, down + hold))


class StatisticalTypingTest(unittest.TestCase):
    def test_variable_lengths_never_create_a_cross_pause_transition(self):
        x = np.vstack((runs(4), runs(5) + 4000, runs(8) + 9000, runs(33) + 15000))
        counts, lengths = timing_counts(x)
        self.assertEqual([5, 8, 33], lengths)
        expected = sum(histogram(runs(n)) for n in lengths)
        np.testing.assert_allclose(counts, expected)
        np.testing.assert_allclose(counts.sum(axis=(0, 2)), [43] * 4)
        np.testing.assert_allclose(histogram(x).sum(axis=(0, 2)), [49] * 4)
        np.testing.assert_allclose(timing_counts(x + 67000)[0], expected)

    def test_tempo_boundaries_and_linear_weights(self):
        for speed, mode in ((139, 0), (140, 1), (219, 1), (220, 2)):
            bins = histogram(runs(5, speed, 75))
            np.testing.assert_allclose(bins.sum((1, 2)), np.eye(3)[mode] * 16)
            np.testing.assert_allclose(bins[mode, 0, 4:6], [2., 2.])
        self.assertRaises(ValueError, histogram, runs(4))

    def test_identical_marginals_can_hide_different_modes(self):
        a = histogram(runs(26, 100, 60)) + histogram(runs(26, 250, 100))
        b = histogram(runs(26, 100, 100)) + histogram(runs(26, 250, 60))
        # Use only the differing hold association, keeping the other three channels identical.
        b[:, 1:] = a[:, 1:]
        pooled, joint = distances(a[None], np.stack((a, b)))
        np.testing.assert_allclose(pooled, [[0., 0.]], atol=1e-12)
        np.testing.assert_allclose(joint, [[0., 1. / 6.]], atol=1e-12)

    def test_tempo_changes_inside_a_run_and_overlaps_keep_their_sign(self):
        down = np.cumsum([0, 100, 100, 100, 100, 260, 260, 260, 260])
        counts = histogram(np.column_stack((down, down + 160)))
        # The mixed four-interval median is 180. The endpoint windows stay in the run.
        np.testing.assert_allclose(counts.sum(axis=(1, 2)), [12., 4., 16.])
        self.assertEqual(4., counts[:, 2, 2].sum())  # Four flights of -60 ms.

    def test_many_short_runs_cannot_support_a_positive_match(self):
        pairs = runs(50)
        pairs += (np.arange(50) // 4 * 3000)[:, None]
        counts, lengths = timing_counts(pairs)
        self.assertEqual([], lengths)
        self.assertFalse(counts.any())
        pooled, joint = distances(counts[None], counts[None])
        self.assertEqual(2., pooled.item())
        self.assertEqual(2., joint.item())
        result = decisions(np.array([[4.]]), np.array([[True]]), {"both": joint}, {"both": .4})
        self.assertFalse(result["guarded"].any())
        self.assertFalse(result["confirmed"].any())

    def test_accumulate_before_applying_support_floor(self):
        sample = histogram(runs(50))
        counts = np.stack([sample, np.zeros_like(sample)] * 3)
        accepted = accumulate(counts, np.arange(6)[None])
        self.assertAlmostEqual(4 * 147, accepted.sum())
        counts[0] = histogram(runs(49))
        missing = accumulate(counts, np.arange(6)[None])
        for score in distances(accepted, missing):
            self.assertEqual(2., score.item())
        self.assertRaises(ValueError, timing_counts, runs(50, hold=0))

    def test_guarded_additions_need_support_and_strict_bounds(self):
        original = np.array([[3., 4., 7., 8., 6., 5.]])
        seq = np.array([[False, False, True, True, True, True]])
        score = np.array([[1., .05, .02, .01, .1, 1.]])
        result = decisions(original, seq, {"both": score}, {"both": .1})
        np.testing.assert_array_equal(result["guarded"], [[True, True, True, False, False, False]])
        np.testing.assert_array_equal(result["confirmed"], [[True, False, True, False, False, False]])
        np.testing.assert_array_equal(result["extended"], [[True, True, True, True, True, True]])
        self.assertRaises(ValueError, decisions, original, seq, {"both": score}, {"both": np.nan})
        self.assertRaises(ValueError, decisions, original, seq, {"both": score * np.nan}, {"both": .1})

    def test_same_guard_for_all_profiles_and_no_gains_from_missing_evidence(self):
        original = np.array([[2., 4., 8., 5., 6.]])
        seq = np.array([[False, False, False, False, True]])
        scores = {name: np.array([[2., .05, .07, 2., .2]])
                  for name in ("pooled", "runs", "modes", "both")}
        result = decisions(original, seq, scores, dict.fromkeys(scores, .1))
        for name in ("guarded", "guarded_pooled", "guarded_runs", "guarded_modes"):
            np.testing.assert_array_equal(result[name], [[True, True, False, False, False]])
        np.testing.assert_array_equal(result["extended"], [[True, True, False, False, True]])

    def test_pooled_improvement_cannot_mask_an_owner_far_increase(self):
        own = np.eye(3, dtype=bool)
        matches = own.copy()
        matches[1, 0] = True
        counts, passed = comparison(matches, own, np.array([[1, 2], [0, 0], [0, 0]]))
        self.assertEqual((0, 1, 1, 0, 1), counts)
        self.assertFalse(passed)

    def test_jvm_trial_ownership_and_coverage(self):
        jar = os.environ.get("TYPING_STUDY_JAR")
        if not jar:
            self.skipTest("Set TYPING_STUDY_JAR for JVM comparisons")
        rows = []
        x = np.arange(50)
        for writer in range(3):
            for visit in (1, 2):
                for i in range(18):
                    pairs = runs(50, 130 + writer * 70, 65 + writer * 25)
                    pairs[:, 0] += (x * 7 + i) % 13
                    pairs[:, 1] += (x * 17 + visit * 19 + i) % 47
                    pairs[20:] += 3000
                    rows.append((writer, visit, pairs.T.flatten()))
        scores = list(trial_scores(Path(jar), rows))
        self.assertEqual(4, len(scores))
        for name, own, control, original, sequential, methods in scores:
            self.assertEqual(3 if name.endswith("within") else 9, int(own.sum()))
            self.assertEqual(2 * own.sum(), (~own).sum())
            self.assertEqual({"pooled", "runs", "modes", "both"}, set(methods))
            for matrix in methods.values():
                self.assertEqual(own.shape, matrix.shape)
                self.assertTrue((matrix[own] < .1).all())
                self.assertTrue((matrix[~own] > .1).all())
            self.assertEqual(own.shape, original.shape)
            self.assertEqual(own.shape, sequential.shape)
            self.assertEqual((3, 2), control.shape)


if __name__ == "__main__":
    unittest.main()
