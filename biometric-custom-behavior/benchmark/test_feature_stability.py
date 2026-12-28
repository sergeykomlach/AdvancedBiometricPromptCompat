import os
from pathlib import Path
import unittest

import numpy as np

from feature_stability import (BASE, SHIFTS, compare_extended, drift_weights, personalized_distance,
                               stability_weights, variants)
from statistical_typing import SHAPE, accumulate, distances, trial_scores


def enrollment(unstable):
    # Each block has 49 transitions per channel. One drifts continuously.
    counts = np.zeros((12, *SHAPE))
    counts[:, 0, :, 0] = 49.
    counts[:, 0, unstable, 0] -= 4 * np.arange(12)
    counts[:, 0, unstable, 1] = 4 * np.arange(12)
    return counts


class FeatureStabilityTest(unittest.TestCase):
    def test_splits_are_balanced_disjoint_and_include_time_drift(self):
        self.assertEqual((4, 12), SHIFTS.shape)
        self.assertEqual(4, len({tuple(row) for row in SHIFTS}))
        for row in SHIFTS:
            self.assertEqual(6, row.sum())
        self.assertTrue(any(np.all(row[:6]) and not np.any(row[6:]) for row in SHIFTS))

    def test_stability_is_private_to_each_enrollment_and_never_updates(self):
        a, b = enrollment(0), enrollment(2)
        blocks = np.concatenate((a, b, enrollment(1)))
        indices = np.arange(24).reshape(2, 12)
        weights = stability_weights(blocks, indices)
        self.assertLess(weights[0, 0, 0], BASE[0, 0])
        self.assertLess(weights[1, 0, 2], BASE[0, 2])
        self.assertGreater(weights[0, 0, 2], BASE[0, 2])
        np.testing.assert_allclose(weights.sum((1, 2)), 1.)
        self.assertTrue((weights > 0.).all())
        frozen = weights.copy()
        blocks[12:] = 0.
        np.testing.assert_array_equal(stability_weights(blocks, indices[:1]), frozen[:1])
        np.testing.assert_array_equal(weights, frozen)

    def test_equal_drift_and_missing_halves_keep_the_prior(self):
        equal = np.zeros((12, *SHAPE))
        equal[:, 0, :, 2] = 49.
        sparse = enrollment(0)
        sparse[:4] = 0.
        refs = np.arange(24).reshape(2, 12)
        both = np.concatenate((equal, sparse))
        self.assertTrue(accumulate(both, refs)[1].any())
        np.testing.assert_allclose(stability_weights(both, refs), np.stack([BASE, BASE]))

    def test_extreme_drift_is_bounded_and_invalid_input_fails(self):
        drift = np.zeros((1, 2, 4))
        drift[0, 0, 0] = 1.
        prior = np.array([[2., 1., 2., 1.], [2., 1., 2., 1.]])
        prior[0, 0] = 1.
        np.testing.assert_allclose(drift_weights(drift)[0], prior / 11.)
        for bad in (-1., np.inf, np.nan):
            drift[0, 0, 0] = bad
            self.assertRaises(ValueError, drift_weights, drift)
        self.assertRaises(ValueError, stability_weights, enrollment(1), np.zeros((1, 12), dtype=int))

    def test_pooled_and_tempo_features_have_separate_weights(self):
        blocks = enrollment(0)
        # Identical marginal histograms, with a changing association to tempo.
        blocks[:, :, 0, :] = 0.
        blocks[:, 0, 0, 0] = 49.
        blocks[:, 1, 0, 0] = np.arange(12) * 4
        blocks[:, 0, 0, 0] -= blocks[:, 1, 0, 0]
        w = stability_weights(blocks, np.arange(12)[None])
        self.assertGreater(w[0, 0, 0], w[0, 1, 0])

    def test_personal_score_is_bound_to_the_claimed_owner_and_missing_is_rejected(self):
        profiles = np.zeros((2, *SHAPE))
        profiles[:, 0, :, 0] = 49.
        probes = profiles.copy()
        probes[0, 0, 0, :2] = [0., 49.]
        probes[1] = 0.
        weights = np.stack([BASE, BASE])
        np.testing.assert_allclose(personalized_distance(profiles, probes, weights),
                                   distances(profiles, probes)[1], atol=1e-14)
        weights[0, :, 0] = 1. / 12.
        weights[0, :, 1] = 1. / 6.
        np.testing.assert_allclose(personalized_distance(profiles, probes, weights),
                                   [[1. / 6., 2.], [1. / 3., 2.]], atol=1e-14)

    def test_variants_hold_cutoff_and_guard_constant_when_isolating_weighting(self):
        original = np.array([[3., 5., 6., 6., 8., 10.]])
        seq = np.array([[False, False, False, False, False, True]])
        scores = {"both": np.array([[2., .03, .25, .1, .01, 2.]]),
                  "personal": np.array([[2., .8, .03, .1, .01, 2.]])}
        limits = {"both": .1, "personal": .2}
        control, candidates = variants(original, seq, scores, limits)
        np.testing.assert_array_equal(control, [[True, True, False, False, False, True]])
        np.testing.assert_array_equal(candidates["replace"], [[True, False, True, True, False, True]])
        np.testing.assert_array_equal(candidates["preserve"], [[True, True, True, True, False, True]])
        np.testing.assert_array_equal(candidates["prior_limit"], [[True, False, True, False, False, True]])
        np.testing.assert_array_equal(candidates["limit_only"], [[True, True, False, True, False, True]])

    def test_per_owner_failure_survives_a_lower_pooled_false_accept_count(self):
        own = np.eye(3, dtype=bool)
        original = np.full((3, 3), 5.)
        seq = np.zeros_like(own)
        old = np.array([[False, True, True], [False, True, False], [False, False, True]])
        new = own.copy()
        new[1, 0] = True
        scores = {"both": np.where(old, .01, .3), "personal": np.where(new, .01, .3)}
        limits = dict.fromkeys(scores, .1)
        result = compare_extended(original, seq, scores, limits, own, old)
        self.assertEqual(((0, 1, 1, 0, 1), 1, False), result["replace"])
        self.assertEqual(((0, 3, 1, 0, 1), 1, False), result["preserve"])
        with self.assertRaises(ValueError):
            compare_extended(original, seq, scores, limits, own, new)

    def test_reject_corrupt_weights_and_enrollment(self):
        sample = enrollment(1)
        refs = np.arange(12)[None]
        for bad in (-1., np.inf, np.nan):
            weights = BASE[None].copy()
            weights[0, 0, 1] = bad
            with self.assertRaises(ValueError):
                personalized_distance(sample[:1], sample[:1], weights)
            broken = sample.copy()
            broken[0, 0, 0, 0] = bad
            with self.assertRaises(ValueError):
                stability_weights(broken, refs)
        for invalid in (refs - 1, refs + 1, refs[:, :-1]):
            with self.assertRaises(ValueError):
                stability_weights(sample, invalid)

    def test_transferring_the_old_cutoff_can_admit_a_calibration_impostor(self):
        # Synthetic gap between the two cutoffs. The original distance alone permits a supplement.
        original = np.array([[3., 6.]])
        seq = np.zeros_like(original, dtype=bool)
        own = np.array([[True, False]])
        scores = {"both": np.array([[.02, .03]]), "personal": np.array([[.01, .0084]])}
        limits = {"both": .00866, "personal": .00672}
        result = compare_extended(original, seq, scores, limits, own, own)
        self.assertEqual(((0, 1, 0, 0, 1), 1, False), result["prior_limit"])
        for rule in ("replace", "preserve", "limit_only"):
            self.assertEqual(((0, 0, 0, 0, 0), 0, False), result[rule])

    def test_jvm_pairing_keeps_previous_scores_and_does_not_train_on_probes(self):
        path = os.environ.get("TYPING_STUDY_JAR")
        if not path:
            self.skipTest("Set TYPING_STUDY_JAR")
        x = np.arange(50)
        rows = []
        for owner in (0, 1):
            for visit in (1, 2):
                for block in range(18):
                    down = (145 + owner * 60) * x + (x * 11 + block) % 27
                    up = down + 75 + (x * 17 + block * 3 + visit * 19) % 41
                    rows.append((owner, visit, np.concatenate((down, up))))
        baseline = list(trial_scores(Path(path), rows))
        weighted = list(trial_scores(Path(path), rows, stability=True))
        self.assertEqual(4, len(weighted))
        for before, after in zip(baseline, weighted, strict=True):
            self.assertEqual(before[0], after[0])
            for i in range(1, 5):
                np.testing.assert_array_equal(before[i], after[i])
            for key in before[-1]:
                np.testing.assert_array_equal(before[-1][key], after[-1][key])
            self.assertEqual(after[1].shape, after[-1]["personal"].shape)
            self.assertTrue(np.isfinite(after[-1]["personal"]).all())


if __name__ == "__main__":
    unittest.main()
