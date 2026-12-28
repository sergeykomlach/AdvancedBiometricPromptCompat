import unittest
from dataclasses import replace
from unittest.mock import patch

import numpy as np

from fusion_typing import (RULES, backgrounds, calibrate, channel_weights, decisions, disjoint_mask,
                           enrollment_parts, instability, scores, summarize)
from rhythm_typing import aggregate, distances, families
from test_rhythm_typing import background, block, example
from test_trusted_typing import LIMITS
from trusted_typing import _evaluate_visits, histograms


def development():
    item = example()
    ids = np.arange(12)
    ref = np.repeat(item.reference, len(ids), axis=0)
    # Histograms in reverse speed order. The first four are slow and the last four fast.
    for i in range(8):
        ref[i] = np.roll(ref[i], 2 - i // 4, axis=0)
    extra = np.repeat(item.extra_refs[0], len(ids), axis=0)
    return replace(item, writers=ids, own=np.eye(len(ids), dtype=bool),
                   reference=ref, extra_refs=(extra,))


def priors():
    return tuple(np.repeat(p[None], 4, axis=0) for p in background())


class FusionTest(unittest.TestCase):
    def test_folds_exclude_both_roles_and_cover_every_pair_including_old_blind_spot(self):
        item = development()
        folds = backgrounds(item)
        self.assertEqual(3, len(folds))
        coverage = np.zeros_like(item.own, dtype=int)
        for expected, (members, _) in enumerate(folds):
            np.testing.assert_array_equal(members, np.arange(expected * 4, expected * 4 + 4))
            keep = disjoint_mask(item.writers, item.writers, members)
            self.assertFalse(keep[members].any())
            self.assertFalse(keep[:, members].any())
            coverage += keep
        self.assertEqual(1, coverage[6, 0])
        self.assertEqual(2, coverage[0, 1])
        self.assertTrue((coverage >= 1).all())
        with self.assertRaises(ValueError):
            backgrounds(replace(item, writers=np.zeros_like(item.writers)))

    def test_calibration_counts_pair_excluded_from_first_two_backgrounds(self):
        item = replace(development(), thresholds=np.ones(12))
        folds = backgrounds(item)
        banks = tuple(bank for _, bank in folds)
        per_fold = []
        for value in (.001, .002, .1):
            distance = np.full((12, 12), .5)
            np.fill_diagonal(distance, 0.)
            # Writer 0 and owner 6 belong to separate folds. Only fold 3 is independent.
            distance[6, 0] = value
            per_fold.append(dict.fromkeys(RULES, distance))
        trials = [(n, item.writers, np.ones_like(item.own), per_fold) for n in range(1, 5)]
        with patch("fusion_typing._trials", return_value=trials):
            limits = calibrate({"usable within": item, "usable between": item}, folds)
            for row in limits.values():
                np.testing.assert_allclose(list(row.values()), .08)
            accepted = decisions(item, banks, limits)
            for step in accepted.values():
                np.testing.assert_array_equal(step["union"], item.own)
            limits[2]["combined"] = np.nan
            with self.assertRaises(ValueError):
                decisions(item, banks, limits)

    def test_tempo_groups_use_enrollment_and_keep_the_global_mean(self):
        item = development()
        order = np.array([0, 4, 8, 9, 1, 5, 2, 6, 10, 11, 3, 7])
        item.reference[:] = item.reference[order]
        members, bank = backgrounds(item)[0]
        mass = bank[0][:, 0].reshape(4, 3, -1).sum(2)
        np.testing.assert_allclose(mass[0], [.5, .25, .25])
        np.testing.assert_array_equal(mass[1:], np.eye(3))
        # A held-out change cannot affect background selection or mass.
        item.probes.fill(0)
        np.testing.assert_allclose(backgrounds(item)[0][1][0], bank[0])
        self.assertEqual(4, len(members))

    def test_drift_and_distinctiveness_have_opposite_effects(self):
        ref = np.array([[[1., 0.], [1., 0.], [.6, .4]]])
        bg = np.full((3, 2), .5)
        weights = channel_weights(ref, bg, np.array([[.1, .5, .1]]))
        self.assertGreater(weights[0, 0], weights[0, 1])
        self.assertGreater(weights[0, 0], weights[0, 2])
        self.assertAlmostEqual(1., weights.sum())
        self.assertLessEqual(weights.max() / weights.min(), 4.)
        with self.assertRaises(ValueError):
            channel_weights(ref, bg, np.array([[0., np.nan, 0.]]))

    def test_half_drift_uses_each_owner_and_visit_only(self):
        x = np.array([[[[1., 0.]], [[0., 1.]]], [[[.5, .5]], [[.5, .5]]]])
        np.testing.assert_allclose(instability((x,)), [[1.], [0.]], atol=1e-12)
        x[0, 1] = 0.
        self.assertTrue(np.isnan(instability((x,))[0, 0]))
        one = x[1:].copy()
        other = one.copy()
        other[..., 0] = 1.
        other[..., 1] = 0.
        self.assertAlmostEqual(1 - np.sqrt(.5), instability((one, other))[0, 0])

    def test_split_does_not_reuse_windows_or_mix_profiles(self):
        rows = [(w, 1, (block() + [0, 30 * w + (i // 6) * 50]).T.ravel())
                for w in range(2) for i in range(12)]
        groups = np.arange(24).reshape(2, 12)
        halves = enrollment_parts(rows, groups, histograms(rows, groups))
        self.assertEqual([(2, 2, 4, 39), (2, 2, 3, 9), (2, 2, 3, 9)],
                         [a.shape for a in halves])
        for owner in range(2):
            for half in range(2):
                indices = groups[owner, 6 * half:6 * half + 6]
                counts = aggregate(rows, indices[None])[0, 0]
                np.testing.assert_allclose(halves[1][owner, half], counts / counts.sum(1, keepdims=True))

    def test_repeated_visit_blocks_half_profiles_and_later_supplements(self):
        rows = [(0, 1, block().T.ravel())] * 12
        later = [(0, 3, (block() + [0, 70]).T.ravel())] * 12
        final = rows[:6]
        aligned = (np.arange(6, 18)[None], np.arange(6)[None],
                   np.ones((1, 1), dtype=bool), np.full((1, 1), 7.), np.zeros((1, 1), dtype=bool))
        visits = list(_evaluate_visits([aligned] * 3, [rows, rows, later], final,
                                        [np.zeros(18, dtype=int)] * 3, LIMITS,
                                        aggregate, enrollment_parts))
        self.assertEqual(2, len(visits))
        for _, _, _, item in visits:
            self.assertTrue(all(f.any() for f in item.parts[0]))
            self.assertFalse(any(f.any() for parts in item.parts[1:] for f in parts))
            self.assertFalse(item.thresholds.any())
            limits = {1: dict.fromkeys(RULES, .8)}
            self.assertFalse(decisions(item, (priors(),) * 3, limits)[4]["union"].any())

    def test_uniform_weights_match_old_fusion_and_tempo_cannot_loosen_it(self):
        ref = families(example())
        bank = priors()
        probe = tuple(.95 * r + .05 * p[None] for r, p in zip(ref, background()))
        drift = tuple(np.zeros(r.shape[:2]) for r in ref)
        expected = distances(ref, probe, background())["fusion"]
        original = scores(ref, probe, bank, drift)
        np.testing.assert_allclose(original["cross"], expected)
        for distribution, p in zip(bank, probe):
            distribution[1] = p[0]
        closer = scores(ref, probe, bank, drift)
        for rule in ("tempo", "combined"):
            self.assertTrue(np.isinf(closer[rule]).all())
        self.assertTrue(np.isfinite(closer["cross"]).all())
        missing = scores(ref, probe, priors(), tuple(v + np.nan for v in drift))
        self.assertTrue(np.isinf(missing["combined"]).all())

    def test_all_folds_must_pass_same_rule_without_looking_at_probe_identity(self):
        item = example()
        parts = tuple(np.repeat(p[:, None], 2, axis=1) for p in families(item))
        item = replace(item, parts=(parts,), original=item.original[:1])
        good = priors()
        neutral = tuple(p.copy() for p in good)
        for p, ref in zip(neutral, families(item)):
            p[:] = ref[0]
        limits = {n: dict.fromkeys(RULES, .2) for n in range(1, 5)}
        matches = decisions(item, (good, good, good), limits)
        self.assertTrue(matches[2]["combined"][0, 0])
        denied = decisions(item, (good, neutral, good), limits)
        self.assertFalse(denied[2]["combined"][0, 0])
        self.assertFalse(denied[2]["union"][0, 0])
        item.thresholds.fill(0.)
        self.assertFalse(any(v.any() for step in decisions(item, (good,) * 3, limits).values()
                             for v in step.values()))

    def test_equal_total_false_acceptances_do_not_hide_a_regressing_profile(self):
        own = np.array([[True, False], [False, True]])
        before = np.array([[False, True], [False, False]])
        after = np.array([[True, False], [True, False]])
        summary = summarize(own, before, before, after)
        self.assertEqual((1, 1, 1, 0, 1, 1, 0), summary[:7])
        self.assertEqual((1, 1), summary[-2:])

    def test_swapping_genuine_or_false_matches_is_not_retention(self):
        own = np.array([[True, True, False, False]])
        before = np.zeros_like(own)
        old = np.array([[True, False, True, False]])
        new = ~old
        row = summarize(own, before, old, new)
        self.assertEqual((1, 1, 1, 1), row[-4:])


if __name__ == "__main__":
    unittest.main()
