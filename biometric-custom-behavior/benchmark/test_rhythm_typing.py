import os
from dataclasses import replace
from pathlib import Path
import unittest

import numpy as np

from duration_typing import single_trials
from rhythm_typing import (METHODS, aggregate, cuts, distances, families, population,
                           rhythm_counts, supplements)
from test_duration_typing import LIMITS, evidence
from trusted_typing import evidence_trials


def block(size=50):
    x = np.arange(size)
    down = x * 120 + (x * 19) % 65
    return np.column_stack((down, down + 60 + x * 13 % 97))


def example():
    item = evidence()
    ref = np.zeros((1, 2, 3, 9))
    ref[..., 0] = 500
    return replace(item, extra_refs=(ref,), extra_probes=np.repeat(ref / 2, 6, axis=0))


def background():
    return tuple(np.full(shape, 1. / shape[1]) for shape in ((4, 39), (3, 9), (3, 9)))


class RhythmTest(unittest.TestCase):
    def test_relative_scale_translation_and_pause_boundaries(self):
        run = block(25)
        counts = rhythm_counts(run)
        np.testing.assert_array_equal(counts, rhythm_counts(run * 2 + 500))
        np.testing.assert_array_equal(counts.sum(2), [[21, 21, 21], [22, 21, 20]])
        np.testing.assert_array_equal(2 * counts, rhythm_counts(np.vstack((run, run + 6000))))
        with self.assertRaises(ValueError):
            rhythm_counts(np.array([[0, 2], [2, 1]]))

    def test_three_four_and_five_press_transitions_keep_order(self):
        # Intervals 90, 60, 30, 20, 100. Only the first and fourth flights overlap.
        down = np.array([0, 90, 150, 180, 200, 300])
        _, micro = rhythm_counts(np.column_stack((down, down + [100, 10, 10, 25, 50, 10])))
        # Overlap counts 1,0,1,1. Longest positions 0,0,2. The last ratio of 4/3 is at the inclusive steady boundary.
        for row, indices in zip(micro, ([3, 1, 4], [0, 2], [1])):
            np.testing.assert_array_equal(row, np.bincount(indices, minlength=9))
        down[-1] += 1
        self.assertEqual(1, rhythm_counts(np.column_stack((down, down + 10)))[1, 2, 2])

    def test_no_bridge_between_windows_and_no_support_from_tiny_fragments(self):
        rows = [(0, 1, block().T.ravel())] * 6
        data = aggregate(rows, np.arange(6)[None])
        np.testing.assert_array_equal(data[0], rhythm_counts(block()) * 6)
        isolated = [(0, 1, np.vstack([block(5) + i * 2500 for i in range(10)]).T.ravel())] * 6
        self.assertFalse(aggregate(isolated, np.arange(6)[None]).any())

    def test_equal_visit_mass_and_missing_enrollment(self):
        item = example()
        first = item.extra_refs[0]
        second = np.roll(first, 1, axis=-1) * .5
        mixed = families(replace(item, extra_refs=(first, second)))
        np.testing.assert_allclose(mixed[1][0, :, :2], .5)
        unsupported = families(replace(item, extra_refs=(first, second * 0)))
        self.assertFalse(unsupported[2].any())

    def test_likelihood_orientation_and_neutral_population(self):
        refs = families(example())
        scores = distances(refs, refs, background())
        self.assertAlmostEqual(0., scores["fusion"][0, 0])
        self.assertLess(scores["llr"][0, 0], 0)
        self.assertLess(scores["micro_llr"][0, 0], 0)
        uniform = tuple(p[None] for p in background())
        neutral = distances(refs, uniform, background())
        self.assertTrue(np.isinf(neutral["fusion"]).all())
        self.assertGreater(neutral["llr"][0, 0], 0.)
        self.assertGreater(neutral["micro_llr"][0, 0], 0.)

    def test_likelihood_matches_two_bin_calculation_and_strict_tie_rejects(self):
        # All three families are the same binary distribution in this example.
        refs = (np.array([[[.75, .25]]]),) * 3
        probes = (np.array([[[1., 0.]]]),) * 3
        prior = (np.array([[.5, .5]]),) * 3
        ratios = distances(refs, probes, prior)
        expected = .995 * np.log(.7475 / .5) + .005 * np.log(.2525 / .5)
        ideal = .995 * np.log(.995 / .5) + .005 * np.log(.005 / .5)
        self.assertAlmostEqual(-expected, ratios["llr"][0, 0])
        self.assertAlmostEqual(-expected, ratios["micro_llr"][0, 0])
        self.assertAlmostEqual(1 - expected / ideal, ratios["fusion"][0, 0])
        limits = {n: dict.fromkeys(METHODS, 0.) for n in range(1, 5)}
        self.assertFalse(supplements(example(), background(), limits)[1]["micro"].any())
        limits[1]["llr"] = np.nan
        with self.assertRaises(ValueError):
            supplements(example(), background(), limits)

    def test_opposite_foreign_visits_cannot_create_a_perfect_fused_match(self):
        item = example()
        item.probes[-2, 0, :, :2] = [200, 0]
        item.probes[-1, 0, :, :2] = [0, 200]
        limits = {n: dict.fromkeys(METHODS, 0.) for n in range(1, 5)}
        for row in limits.values():
            row["fusion"] = .001
        self.assertTrue(supplements(item, background(), limits)[2]["fusion"][0, 0])
        for decisions in supplements(item, background(), limits).values():
            self.assertFalse(decisions["fusion"][0, -2:].any())

    def test_margins_and_background_exclusion(self):
        own = np.eye(4, dtype=bool)
        ids = np.array([4, 8, 9, 12])
        item = example()
        probes = np.repeat(item.probes[:1], 4, axis=0)
        refs = np.repeat(item.reference, 4, axis=0)
        features = np.repeat(item.extra_refs[0], 4, axis=0)
        sample = replace(item, own=own, writers=ids, reference=refs, probes=probes,
                         extra_refs=(features,), extra_probes=features.copy())
        pop, excluded = population(sample, 2)
        np.testing.assert_array_equal(excluded, [4, 8])
        before = tuple(v.copy() for v in pop)
        refs[2:] = 0.
        sample.extra_probes.fill(0)
        for a, b in zip(before, population(sample, 2)[0]):
            np.testing.assert_array_equal(a, b)
        # Strong out-of-split scores and genuine scores cannot move a cutoff.
        scores = {m: np.full((4, 4), -10.) for m in METHODS}
        for m in METHODS:
            scores[m][2, 3] = -.2 if "llr" in m else .2
            scores[m][3, 2] = -.1 if "llr" in m else .3
        actual = cuts(scores, own, ids, excluded, ids)
        for m in METHODS:
            self.assertAlmostEqual(-.25 if "llr" in m else .16, actual[m])
        with self.assertRaises(ValueError):
            cuts(scores, own, ids, ids, ids)

    def test_no_approval_missing_block_and_strict_guard(self):
        item = example()
        limits = {n: {m: (-.001 if "llr" in m else .1) for m in METHODS} for n in range(1, 5)}
        initial = item.baseline.copy()
        outcomes = supplements(item, background(), limits)
        self.assertTrue(outcomes[1]["micro"][0, 0])
        self.assertTrue(outcomes[2]["fusion"][0, 0])
        np.testing.assert_array_equal(item.baseline, initial)
        item.extra_probes[0].fill(0)
        for group in supplements(item, background(), limits).values():
            self.assertFalse(group["fusion"][0, 0])
        item.thresholds.fill(0)
        self.assertFalse(any(v.any() for g in supplements(item, background(), limits).values()
                             for v in g.values()))
        item.thresholds.fill(.006)
        item.original.fill(8.)
        self.assertFalse(any(v.any() for g in supplements(item, background(), limits).values()
                             for v in g.values()))

    @unittest.skipUnless(os.environ.get("TYPING_STUDY_JAR"), "Set TYPING_STUDY_JAR")
    def test_jvm_alignment_with_extra_authors_and_single_or_three_visits(self):
        jar = Path(os.environ["TYPING_STUDY_JAR"])
        data = []
        for w in range(3):
            visits = []
            for v in range(4):
                blocks = []
                for i in range(24):
                    x = np.arange(50)
                    down = (140 + 40 * w) * x + (x * 11 + i) % 27
                    up = down + 70 + (x * 17 + i * 3 + v * 19) % 41
                    blocks.append(np.concatenate((down, up)))
                visits.append(blocks)
            data.append(visits)
        rows = [(w, v, b) for w in range(3) for v in (1, 2) for b in data[w][v - 1]]
        plain = dict(single_trials(jar, rows, LIMITS))
        extra = dict(single_trials(jar, rows, LIMITS, extract=aggregate))
        self.assertEqual(4, len(extra))
        for name, item in extra.items():
            np.testing.assert_array_equal(item.baseline, plain[name].baseline)
            self.assertEqual(len(item.writers), len(item.extra_probes))
            self.assertEqual(1, len(item.extra_refs))
        trials = list(evidence_trials(jar, data[:2], LIMITS, extra=rows[-48:], extract=aggregate))
        self.assertEqual(4, len(trials))
        for _, visit, _, _, item in trials:
            self.assertEqual(visit, len(item.extra_refs))
            self.assertEqual(2, len(item.extra_refs[0]))
            self.assertEqual(12, len(item.extra_probes))
            self.assertFalse(item.own[:, -4:].any())


if __name__ == "__main__":
    unittest.main()
