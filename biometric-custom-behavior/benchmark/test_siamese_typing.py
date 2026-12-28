import unittest
from pathlib import Path

import numpy as np

from siamese_typing import (calibrate, channels, compare, development_split, read_study,
                            cosine_distance, separated_genuine, train_encoder)


def window(seed):
    index = np.arange(50)
    down = 150 * index + (index * 11 + seed) % 31
    return [*down, *(down + 60 + (seed + index * 17) % 41)]


class SiameseStudyTest(unittest.TestCase):
    def test_no_absolute_times_and_no_unpaired_release(self):
        values = np.array([window(1), window(2)])
        np.testing.assert_array_equal(channels(values), channels(values + 40000))
        self.assertEqual((2, 49, 4), channels(values).shape)
        values[0, 50] = values[0, 0]
        with self.assertRaises(ValueError):
            channels(values)
        with self.assertRaises(ValueError):
            channels(values[:, :-1])

    def test_no_writer_leakage(self):
        train, calibration = development_split(range(49))
        self.assertEqual((32, 17), (len(train), len(calibration)))
        self.assertTrue(train.isdisjoint(calibration))
        self.assertEqual((train, calibration), development_split(reversed(range(49))))
        with self.assertRaises(ValueError):
            development_split([0] * 49)

    def test_scalar_cutoff_uses_only_closest_non_owner_and_strict_comparison(self):
        genuine = np.array([[True, True, False], [False, False, True]])
        distances = np.array([[0.01, 0.02, 0.5], [1., 0.25, 0.3]])
        self.assertAlmostEqual(0.2, calibrate([(distances, genuine)]))
        with self.assertRaises(ValueError):
            calibrate([(np.full_like(distances, np.nan), genuine)])
        with self.assertRaises(ValueError):
            calibrate([(distances, np.ones_like(genuine))])
        result = compare(distances, genuine, 0.25, np.array([[1, 0], [0, 0]]))
        self.assertEqual((1, 0, 1, 1, 0), result)

    def test_zero_false_match_bound_is_global_and_excludes_ties(self):
        own = np.eye(3, dtype=bool)
        scores = np.array([[.02, .5, .3], [.4, .1, .4], [.1, .5, .12]])
        self.assertEqual(1, separated_genuine(scores, own))
        with self.assertRaises(ValueError):
            separated_genuine(scores, np.ones_like(own))

    def test_lower_pooled_far_cannot_hide_an_owner_regression(self):
        own = np.eye(3, dtype=bool)
        scores = np.array([[.1, 1., 1.], [.1, .1, 1.], [1., 1., .1]])
        control = np.array([[1, 2], [1, 0], [0, 0]])
        self.assertEqual((0, 1, 2, 0, 1), compare(scores, own, .5, control))

    def test_embeddings_are_shared_and_normalized_after_pooling(self):
        x = np.stack([window(i) for i in range(24)])
        encode = train_encoder(channels(x), [(range(6), range(6, 12)), (range(12, 18), range(18, 24))],
                               steps=2)
        z = encode(channels(x))
        self.assertTrue(np.isfinite(z).all())
        np.testing.assert_allclose(z, encode(channels(x)), atol=1e-6)
        a = np.stack([z[:6], z[6:12]])
        d = cosine_distance(a, a)
        np.testing.assert_allclose(d, d.T, atol=1e-6)
        np.testing.assert_allclose(np.diag(d), 0., atol=1e-6)

    def test_jvm_splits_both_references_and_honors_the_deadline(self):
        import os
        jars = os.environ.get("SIAMESE_STUDY_JARS")
        if not jars:
            self.skipTest("Set SIAMESE_STUDY_JARS to the two benchmark jars")
        rows = [(owner, session, window(53 * owner + 19 * session + i))
                for owner in range(2) for session in (1, 2) for i in range(18)]
        for seconds, jar in zip((30, 60), jars.split(os.pathsep), strict=True):
            for timeout in (30000, 60000):
                block = window(13)
                block[-1] = block[0] + timeout
                rows.append((1, 2, block))
            study = read_study(Path(jar), rows, seconds)
            self.assertEqual(72 + int(seconds == 60), len(study.valid))
            reference, probes, own, control = study.protocols["usable within"]
            self.assertEqual((2, 12), reference.shape)
            self.assertEqual((2, 6), probes.shape)
            self.assertFalse(set(reference.flat) & set(probes.flat))
            np.testing.assert_array_equal(own, np.eye(2, dtype=bool))
            self.assertEqual((2, 2, 2), control.shape)
            del rows[-2:]


if __name__ == "__main__":
    unittest.main()
