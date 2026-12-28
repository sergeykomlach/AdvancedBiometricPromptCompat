import hashlib
import io
import os
from pathlib import Path
import unittest
from unittest.mock import patch
from zipfile import ZipFile

import numpy as np

from sequential_typing import tappy_days, tappy_rows
from statistical_typing import SHAPE, trial_scores
from feature_stability import BASE, variants
from trusted_typing import TrustedProfile, candidates, compare, paired_trials

LIMITS = {"both": .008, "personal": .006}


def sample(bin_index, size=500):
    counts = np.zeros(SHAPE)
    counts[0, :, bin_index] = size
    return counts


class TrustedTypingTest(unittest.TestCase):
    def test_only_preapproved_owner_session_can_update_and_only_once(self):
        original = sample(0)
        grants = {(1, 1): original, (2, 2): sample(2), (1, 3): sample(1, 300)}
        profile = TrustedProfile(1, lambda key: grants.pop(key, None))
        self.assertTrue(profile.enroll(1))
        original.fill(0)
        self.assertFalse(profile.enroll(1))
        self.assertFalse(profile.enroll(2))
        self.assertIn((2, 2), grants)
        self.assertIsNone(profile.snapshot())
        self.assertTrue(profile.enroll(3))
        grants[1, 2] = sample(3)
        grants[1, 4] = sample(4)
        self.assertFalse(profile.enroll(2))
        self.assertFalse(profile.enroll(4))
        pooled, weights, threshold = profile.snapshot()
        np.testing.assert_allclose(pooled, (sample(0, 1) + sample(1, 1)) / 2)
        np.testing.assert_allclose(weights, BASE)
        self.assertGreater(threshold, LIMITS["personal"])
        pooled.fill(0)
        np.testing.assert_allclose(profile.snapshot()[0].sum(), 4.)

    def test_invalid_grant_is_consumed_without_poisoning_history(self):
        inconsistent = sample(1)
        inconsistent[0, 0, 1] -= 1
        for invalid in (inconsistent, "500", sample(0), sample(1, 293), sample(1, 589), sample(1, np.nan),
                        sample(1, -1), np.ones((4, 13)), sample(1, np.inf)):
            grants = {(0, 1): sample(0), (0, 2): invalid, (0, 3): sample(2)}
            profile = TrustedProfile(0, lambda key: grants.pop(key, None))
            self.assertTrue(profile.enroll(1))
            self.assertFalse(profile.enroll(2))
            self.assertNotIn((0, 2), grants)
            self.assertIsNone(profile.snapshot())
            self.assertTrue(profile.enroll(3))
            np.testing.assert_allclose(profile.snapshot()[0], (sample(0, 1) + sample(2, 1)) / 2)

    def test_only_unstable_channel_is_downweighted_and_limit_is_personal(self):
        changed = sample(0)
        changed[0, 0] = sample(1)[0, 0]
        approved = {(1, 1): sample(0), (1, 2): changed, (1, 3): sample(0, 499)}
        profile = TrustedProfile(1, lambda key: approved.pop(key, None))
        for visit in (1, 2, 3):
            self.assertTrue(profile.enroll(visit))
        _, weights, _ = profile.snapshot()
        self.assertLess(weights[0, 0], BASE[0, 0])
        self.assertAlmostEqual(1., weights.sum())
        stable = TrustedProfile(1, lambda key: sample(0, 400 + key[1]))
        stable.enroll(1)
        stable.enroll(2)
        self.assertAlmostEqual(1 / 294, stable.snapshot()[2])

    def test_strict_guards_and_no_gain_on_unapproved_profiles(self):
        first = np.array([[True, False, False, False, False, False]])
        later = np.ones_like(first)
        original = np.array([[[9., 8., 7., 7., 7., 9.]], [[9., 8., 8., 7., 7., 7.]]])
        pooled = np.array([[2., 0., .006, .004, .003, .003]])
        for ready in (True, False):
            rules = candidates(np.stack((first, later)), original, pooled,
                               np.array([.004]), np.array([ready]), LIMITS)
            expected = [[True, False, False, False, True, True]] if ready else first
            np.testing.assert_array_equal(expected, rules["pooled"])
            joint = [[True, False, False, True, True, False]] if ready else first
            np.testing.assert_array_equal(joint, rules["corroborated"])
        rules = candidates(np.stack((first, later)), original, pooled,
                           np.array([.1]), np.array([True]), LIMITS)
        self.assertFalse(rules["pooled"][0, 2])

    def test_false_match_moving_to_another_owner_fails_even_with_lower_frr(self):
        own = np.eye(2, dtype=bool)
        before = np.array([[False, True], [False, False]])
        after = np.array([[True, False], [True, True]])
        counts, added, lost, passed = compare(own, before, after)
        self.assertEqual(((0, 1, 2, 0, 1), 1, 0, False), (counts, added, lost, passed))

    def test_one_permissive_reference_cannot_admit_two_new_impostor_trials(self):
        own = np.array([[True, False, False]])
        first = np.zeros_like(own)
        original = np.array([[[7., 9., 9.]], [[7., 8., 8.]], [[3., 3., 3.]]])
        preserve = original < 4.
        rules = candidates(preserve, original, np.array([[.002, .01, .01]]),
                           np.array([.005]), np.array([True]), LIMITS)
        self.assertEqual(((0, 2, 1, 0, 1), 2, 0, False), compare(own, first, rules["any"]))
        for method in ("pooled", "corroborated", "combined"):
            self.assertEqual(((0, 0, 1, 0, 0), 0, 0, True), compare(own, first, rules[method]))

    def test_day_boundaries_and_original_two_visit_mapping(self):
        data = io.BytesIO()
        with ZipFile(data, "w") as archive:
            for owner, days in (("a", [4, 2, 3, 1, 5]), ("b", [1])):
                key = owner * 10
                archive.writestr(key + ".txt", "".join(
                    f"{key} 23010{d} 10:00:{i // 100:02d}.{i % 100:02d}0 L {70+d} x x x\n"
                    for d in days for i in range(900)))
        raw = data.getvalue()
        with patch("sequential_typing.TAPPY_SHA256", hashlib.sha256(raw).hexdigest()):
            legacy = list(tappy_rows(io.BytesIO(raw)))
            sessions = list(tappy_days(io.BytesIO(raw), 4))
        self.assertEqual([(0, 1, 71), (0, 2, 72), (1, 2, 71)],
                         [(w, v, b[50]) for w, v, b in legacy[::18]])
        self.assertEqual([[71, 72, 73, 74], [71]],
                         [[day[0][50] for day in visits] for visits in sessions])

    @unittest.skipUnless(os.environ.get("TYPING_STUDY_JAR"), "Set TYPING_STUDY_JAR")
    def test_same_last_visit_probes_and_original_preserve_after_cohort_intersection(self):
        jar = Path(os.environ["TYPING_STUDY_JAR"])
        x = np.arange(50)
        data = []
        for owner in range(3):
            visits = []
            for visit in range(4):
                blocks = []
                for i in range(18 if (owner, visit) != (1, 1) else 11):
                    down = (145 + owner * 60) * x + (x * 11 + i) % 27
                    up = down + 75 + (x * 17 + i * 3 + visit * 19) % 41
                    blocks.append(np.concatenate((down, up)))
                visits.append(blocks)
            data.append(visits)
        paired = list(paired_trials(jar, data, LIMITS))
        self.assertEqual(4, len(paired))
        expected_trials = {}
        for method, n, own, controls, rules in paired:
            self.assertEqual((2, 6), own.shape)
            self.assertEqual(6, own.sum())
            self.assertIn(n, (2, 3))
            self.assertTrue((rules["pooled"] | ~controls["first"]).all())
            for key, index in (("first", 0), ("latest", n-1)):
                rows = [(w, v, block) for w in (0, 2) for v, j in ((1, index), (2, 3))
                        for block in data[w][j]]
                if index not in expected_trials:
                    expected_trials[index] = {t[0]: t for t in trial_scores(jar, rows, stability=True)}
                _, labels, _, orig, seq, stats = expected_trials[index][method]
                np.testing.assert_array_equal(labels, own)
                expected = variants(orig, seq, stats, LIMITS)[1]["preserve"]
                np.testing.assert_array_equal(expected, controls[key])

        # A separate population may share numeric labels. Its probes can never be genuine.
        extra = [(0, visit, block) for visit in (1, 2) for block in data[1][visit + 1]]
        stress = list(paired_trials(jar, data, LIMITS, extra=extra))
        self.assertEqual(len(paired), len(stress))
        for standard, extended in zip(paired, stress, strict=True):
            self.assertEqual(standard[:2], extended[:2])
            self.assertEqual((2, 9), extended[2].shape)
            self.assertFalse(extended[2][:, 6:].any())
            np.testing.assert_array_equal(standard[2], extended[2][:, :6])
            for group in (3, 4):
                for key, scores in standard[group].items():
                    np.testing.assert_array_equal(scores, extended[group][key][:, :6])


if __name__ == "__main__":
    unittest.main()
