"""Synthetic checks of the evaluation protocol. No corpus, network or model files."""
import unittest

import numpy as np

from train import partition, threshold


class ProtocolTest(unittest.TestCase):
    def test_subject_groups_have_disjoint_roles(self):
        rows = np.array([[group, trial, 1] for group in range(4) for trial in range(3)])
        fit, calibration, test = partition(rows, True)
        self.assertEqual([0] * 3 + [1] * 3, list(rows[fit, 0]))
        self.assertEqual([2] * 3, list(rows[calibration, 0]))
        self.assertEqual([3] * 3, list(rows[test, 0]))
        for invalid in (rows[:-1], rows[rows[:, 1] != 2], np.vstack([rows, [4, 0, 0]])):
            with self.assertRaises(ValueError):
                partition(invalid, True)
        with self.assertRaises(ValueError):
            partition(rows, False)

    def test_imitation_threshold_is_independent_of_random_population_and_strict_on_ties(self):
        labels = np.array([0] + [1] * 500 + [2] * 2)
        scores = np.array([.95] + [.1] * 500 + [.9, .9], dtype=np.float32)
        self.assertEqual([True] + [False] * 502, list(scores >= threshold(scores, labels)))
        self.assertAlmostEqual(0.1, threshold(scores[:-2], labels[:-2]), places=6)

    def test_invalid_calibration_does_not_emit_a_threshold(self):
        for value in (float("nan"), float("inf"), -0.1, 1.0):
            with self.assertRaises(ValueError):
                threshold(np.array([.2, .4, value]), np.array([0, 1, 2]))
        with self.assertRaises(ValueError):
            threshold(np.array([.1]), np.array([0]))


if __name__ == "__main__":
    unittest.main()
